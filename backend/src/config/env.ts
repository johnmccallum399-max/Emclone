import "dotenv/config";
import { z } from "zod";

const envSchema = z.object({
  NODE_ENV: z.enum(["development", "production", "test"]).default("development"),
  PORT: z.coerce.number().int().positive().default(4000),
  // Interface to bind. Hosted deployments need 0.0.0.0; the local launcher sets 127.0.0.1.
  HOST: z.string().default("0.0.0.0"),
  // Optional path to a built frontend (frontend/dist). When set, the backend serves it,
  // so the whole app runs from one local port.
  FRONTEND_DIST: z.string().optional(),
  CORS_ORIGIN: z.string().default("http://localhost:5173"),

  JWT_SECRET: z.string().min(16, "JWT_SECRET must be at least 16 characters"),
  JWT_EXPIRES_IN: z.string().default("12h"),
  APP_USERNAME: z.string().default("admin"),
  APP_PASSWORD: z.string().default(""),

  OPENAI_API_KEY: z.string().min(1, "OPENAI_API_KEY is required"),
  OPENAI_MODEL: z.string().default("gpt-4o-mini"),
  OPENAI_TTS_MODEL: z.string().default("tts-1"),
  OPENAI_TTS_VOICE: z.string().default("alloy"),
  OPENAI_STT_MODEL: z.string().default("whisper-1"),
  OPENAI_REALTIME_MODEL: z.string().default("gpt-realtime"),

  DATABASE_URL: z.string().optional(),
  // Vercel's filesystem is read-only except /tmp (and /tmp isn't persisted
  // across invocations or deployments). Default there so a deploy without
  // DATABASE_URL yet boots instead of crashing with EROFS; set DATABASE_URL
  // for real persistence.
  SQLITE_PATH: z.string().default(() => (process.env.VERCEL ? "/tmp/app.db" : "./data/app.db")),

  // Lets hub agents run local vendor CLIs signed in with the user's own
  // subscription. Off by default: only enable on a machine you control.
  HUB_ENABLE_CLI_AGENTS: z
    .enum(["true", "false"])
    .default("false")
    .transform((value) => value === "true"),
  HUB_CLI_TIMEOUT_MS: z.coerce.number().int().positive().default(300000),

  TAVILY_API_KEY: z.string().optional(),

  // Voice cloning (owner's own voice) via ElevenLabs. Optional: without a key
  // the clone endpoints report "unavailable" and speech falls back to OpenAI TTS.
  ELEVENLABS_API_KEY: z.string().optional(),
  ELEVENLABS_TTS_MODEL: z.string().default("eleven_multilingual_v2"),
  PLACEHOLDER_API_URL: z.string().optional(),

  RATE_LIMIT_WINDOW_MS: z.coerce.number().int().positive().default(60000),
  RATE_LIMIT_MAX: z.coerce.number().int().positive().default(60),

  LOG_LEVEL: z.string().default("info"),
});

export type Env = z.infer<typeof envSchema>;

function loadEnv(): Env {
  const parsed = envSchema.safeParse(process.env);
  if (!parsed.success) {
    const issues = parsed.error.issues
      .map((issue) => `  - ${issue.path.join(".")}: ${issue.message}`)
      .join("\n");
    throw new Error(`Invalid environment configuration:\n${issues}`);
  }
  return parsed.data;
}

export const env = loadEnv();

export const isProduction = env.NODE_ENV === "production";
export const isTest = env.NODE_ENV === "test";
