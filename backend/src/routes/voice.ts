import { Router } from "express";
import multer from "multer";
import { toFile } from "openai";
import { z } from "zod";
import { env } from "../config/env.js";
import { getDb } from "../db/index.js";
import { requireAuth } from "../middleware/auth.js";
import { HttpError } from "../middleware/errorHandler.js";
import { openai } from "../services/openaiClient.js";
import {
  ElevenLabsUnavailableError,
  createVoiceClone,
  deleteVoice,
  isElevenLabsConfigured,
  synthesize,
} from "../services/elevenlabs.js";
import { createRealtimeSession } from "../services/realtime.js";
import { asyncHandler } from "../utils/asyncHandler.js";

export const voiceRouter = Router();

voiceRouter.use(requireAuth);

const upload = multer({ storage: multer.memoryStorage(), limits: { fileSize: 25 * 1024 * 1024 } });

/**
 * Mints an ephemeral session for the OpenAI Realtime API ("realtime" voice
 * mode). The browser uses the returned client secret to open a direct
 * WebRTC connection to OpenAI - our long-lived API key never leaves the
 * server.
 */
voiceRouter.post(
  "/realtime-session",
  asyncHandler(async (req, res) => {
    const { persona } = await getDb().getSettings(req.userId!);
    try {
      const session = await createRealtimeSession(persona.systemPrompt);
      res.json(session);
    } catch (err) {
      throw new HttpError(502, (err as Error).message);
    }
  })
);

/** Speech-to-text for the "pipeline" and "browser" voice modes. */
voiceRouter.post(
  "/transcribe",
  upload.single("audio"),
  asyncHandler(async (req, res) => {
    if (!req.file) throw new HttpError(400, "An 'audio' file is required");

    const file = await toFile(req.file.buffer, req.file.originalname || "audio.webm");
    const transcription = await openai.audio.transcriptions.create({
      file,
      model: env.OPENAI_STT_MODEL,
    });

    res.json({ text: transcription.text });
  })
);

const speakSchema = z.object({
  text: z.string().min(1).max(4000),
  /** "clone" speaks in the owner's ElevenLabs voice clone instead of OpenAI TTS. */
  voice: z.enum(["default", "clone"]).optional(),
});

/** Text-to-speech for the "pipeline" and "browser" voice modes, and the owner's voice clone. */
voiceRouter.post(
  "/speak",
  asyncHandler(async (req, res) => {
    const parsed = speakSchema.safeParse(req.body);
    if (!parsed.success) throw new HttpError(400, "A non-empty 'text' string is required");

    let buffer: Buffer;
    if (parsed.data.voice === "clone") {
      const clone = await getDb().getVoiceClone(req.userId!);
      if (!clone) throw new HttpError(409, "No voice clone yet: record one first");
      buffer = await withElevenLabs(() => synthesize(clone.voiceId, parsed.data.text));
    } else {
      const speech = await openai.audio.speech.create({
        model: env.OPENAI_TTS_MODEL,
        voice: env.OPENAI_TTS_VOICE as any,
        input: parsed.data.text,
        response_format: "mp3",
      });
      buffer = Buffer.from(await speech.arrayBuffer());
    }

    res.setHeader("Content-Type", "audio/mpeg");
    res.send(buffer);
  })
);

// ---- Voice clone (the owner's own voice) -------------------------------------

async function withElevenLabs<T>(call: () => Promise<T>): Promise<T> {
  try {
    return await call();
  } catch (err) {
    if (err instanceof ElevenLabsUnavailableError) throw new HttpError(503, err.message);
    throw new HttpError(502, (err as Error).message);
  }
}

const sampleUpload = multer({
  storage: multer.memoryStorage(),
  limits: { fileSize: 10 * 1024 * 1024, files: 10 },
});

const cloneSchema = z.object({
  name: z.string().trim().min(1).max(100).default("My voice"),
  // The speaker must confirm the recordings are their own voice.
  consent: z.literal("true"),
});

voiceRouter.get(
  "/clone",
  asyncHandler(async (req, res) => {
    const clone = await getDb().getVoiceClone(req.userId!);
    res.json({ available: isElevenLabsConfigured(), clone });
  })
);

/** Creates (or replaces) the owner's voice clone from uploaded recordings ("samples"). */
voiceRouter.post(
  "/clone",
  sampleUpload.array("samples", 10),
  asyncHandler(async (req, res) => {
    const parsed = cloneSchema.safeParse(req.body ?? {});
    if (!parsed.success) {
      throw new HttpError(400, "Confirm the recordings are your own voice ('consent' must be \"true\")");
    }
    const files = (req.files as Express.Multer.File[] | undefined) ?? [];
    if (files.length === 0) throw new HttpError(400, "At least one 'samples' recording is required");

    const db = getDb();
    const previous = await db.getVoiceClone(req.userId!);
    const voiceId = await withElevenLabs(() =>
      createVoiceClone(
        parsed.data.name,
        files.map((f) => ({ buffer: f.buffer, filename: f.originalname || "sample.m4a", mimetype: f.mimetype }))
      )
    );
    const clone = await db.setVoiceClone(req.userId!, voiceId, parsed.data.name);

    // Replacing a clone: remove the old voice so it doesn't linger in the account.
    if (previous && previous.voiceId !== voiceId) {
      await deleteVoice(previous.voiceId).catch(() => undefined);
    }
    res.status(201).json({ clone });
  })
);

voiceRouter.delete(
  "/clone",
  asyncHandler(async (req, res) => {
    const db = getDb();
    const clone = await db.getVoiceClone(req.userId!);
    if (clone) {
      await withElevenLabs(() => deleteVoice(clone.voiceId));
      await db.deleteVoiceClone(req.userId!);
    }
    res.status(204).send();
  })
);
