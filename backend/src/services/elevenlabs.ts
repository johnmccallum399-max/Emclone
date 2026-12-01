import { env } from "../config/env.js";

const API = "https://api.elevenlabs.io/v1";

export class ElevenLabsUnavailableError extends Error {
  constructor() {
    super("Voice cloning is not configured: set ELEVENLABS_API_KEY on the backend.");
  }
}

function apiKey(): string {
  if (!env.ELEVENLABS_API_KEY) throw new ElevenLabsUnavailableError();
  return env.ELEVENLABS_API_KEY;
}

export function isElevenLabsConfigured(): boolean {
  return Boolean(env.ELEVENLABS_API_KEY);
}

async function failure(response: Response, action: string): Promise<Error> {
  const text = await response.text().catch(() => "");
  return new Error(`ElevenLabs ${action} failed (${response.status}): ${text.slice(0, 300)}`);
}

export interface VoiceSample {
  buffer: Buffer;
  filename: string;
  mimetype: string;
}

/**
 * Instant Voice Clone: uploads the owner's recordings and returns the new
 * voice id. The caller is responsible for having the speaker's consent.
 */
export async function createVoiceClone(name: string, samples: VoiceSample[]): Promise<string> {
  const form = new FormData();
  form.append("name", name);
  form.append("description", "Owner's own voice, cloned for their personal assistant.");
  form.append("remove_background_noise", "true");
  for (const sample of samples) {
    form.append("files", new Blob([sample.buffer], { type: sample.mimetype }), sample.filename);
  }

  const response = await fetch(`${API}/voices/add`, {
    method: "POST",
    headers: { "xi-api-key": apiKey() },
    body: form,
  });
  if (!response.ok) throw await failure(response, "voice clone");
  const data = (await response.json()) as { voice_id?: string };
  if (!data.voice_id) throw new Error("ElevenLabs voice clone response did not include a voice_id");
  return data.voice_id;
}

export async function deleteVoice(voiceId: string): Promise<void> {
  const response = await fetch(`${API}/voices/${encodeURIComponent(voiceId)}`, {
    method: "DELETE",
    headers: { "xi-api-key": apiKey() },
  });
  // Already gone upstream is fine: the goal is that it no longer exists.
  if (!response.ok && response.status !== 404) throw await failure(response, "voice delete");
}

/** Text-to-speech in the given voice; returns MP3 bytes. */
export async function synthesize(voiceId: string, text: string): Promise<Buffer> {
  const response = await fetch(
    `${API}/text-to-speech/${encodeURIComponent(voiceId)}?output_format=mp3_44100_128`,
    {
      method: "POST",
      headers: { "xi-api-key": apiKey(), "Content-Type": "application/json", Accept: "audio/mpeg" },
      body: JSON.stringify({ text, model_id: env.ELEVENLABS_TTS_MODEL }),
    }
  );
  if (!response.ok) throw await failure(response, "speech");
  return Buffer.from(await response.arrayBuffer());
}
