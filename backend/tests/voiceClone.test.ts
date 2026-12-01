import type { Express } from "express";
import request from "supertest";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";

// Must be set before the env module is first imported (modules are isolated per test file).
process.env.ELEVENLABS_API_KEY = "test-eleven-key";

const { createApp } = await import("../src/app.js");
const { setDb } = await import("../src/db/index.js");
const { SqliteAdapter } = await import("../src/db/sqlite.js");
const { ensureSeedUser } = await import("../src/services/bootstrap.js");

const realFetch = globalThis.fetch;

/** Routes ElevenLabs calls to a fake; anything else goes to the real fetch (supertest uses http, not fetch). */
function stubElevenLabs(handler: (url: string, init?: RequestInit) => Response) {
  const calls: { url: string; init?: RequestInit }[] = [];
  vi.stubGlobal("fetch", async (input: any, init?: RequestInit) => {
    const url = typeof input === "string" ? input : input.url;
    if (!url.startsWith("https://api.elevenlabs.io/")) return realFetch(input, init);
    calls.push({ url, init });
    return handler(url, init);
  });
  return calls;
}

describe("voice clone routes", () => {
  let app: Express;
  let token: string;
  const auth = () => ({ Authorization: `Bearer ${token}` });

  beforeAll(async () => {
    const db = new SqliteAdapter(":memory:");
    await db.init();
    setDb(db);
    await ensureSeedUser();
    app = createApp();
    const login = await request(app).post("/api/auth/login").send({ username: "testuser", password: "testpass" });
    token = login.body.token;
  });

  afterEach(() => vi.unstubAllGlobals());

  it("reports availability and no clone initially", async () => {
    const res = await request(app).get("/api/voice/clone").set(auth());
    expect(res.status).toBe(200);
    expect(res.body).toEqual({ available: true, clone: null });
  });

  it("refuses to clone without explicit consent", async () => {
    const calls = stubElevenLabs(() => new Response("{}"));
    const res = await request(app)
      .post("/api/voice/clone")
      .set(auth())
      .attach("samples", Buffer.from("audio"), { filename: "a.m4a", contentType: "audio/mp4" });
    expect(res.status).toBe(400);
    expect(calls).toHaveLength(0);
  });

  it("creates a clone, speaks with it, replaces it, then deletes it", async () => {
    let nextId = 1;
    const calls = stubElevenLabs((url, init) => {
      if (url.endsWith("/voices/add")) return Response.json({ voice_id: `voice_${nextId++}` });
      if (url.includes("/text-to-speech/")) return new Response(Buffer.from("MP3DATA"), { status: 200 });
      if (init?.method === "DELETE") return new Response(null, { status: 200 });
      return new Response("unexpected", { status: 500 });
    });

    const created = await request(app)
      .post("/api/voice/clone")
      .set(auth())
      .field("name", "Me")
      .field("consent", "true")
      .attach("samples", Buffer.from("audio-1"), { filename: "one.m4a", contentType: "audio/mp4" })
      .attach("samples", Buffer.from("audio-2"), { filename: "two.m4a", contentType: "audio/mp4" });
    expect(created.status).toBe(201);
    expect(created.body.clone).toMatchObject({ voiceId: "voice_1", name: "Me" });
    expect(calls[0].init?.headers).toMatchObject({ "xi-api-key": "test-eleven-key" });
    const sent = calls[0].init?.body as FormData;
    expect(sent.getAll("files")).toHaveLength(2);

    const spoken = await request(app)
      .post("/api/voice/speak")
      .set(auth())
      .send({ text: "Standing by.", voice: "clone" })
      .buffer(true)
      .parse((res, cb) => {
        const chunks: Buffer[] = [];
        res.on("data", (c: Buffer) => chunks.push(c));
        res.on("end", () => cb(null, Buffer.concat(chunks)));
      });
    expect(spoken.status).toBe(200);
    expect(spoken.headers["content-type"]).toContain("audio/mpeg");
    expect((spoken.body as Buffer).toString()).toBe("MP3DATA");
    expect(calls.at(-1)!.url).toContain("/text-to-speech/voice_1");

    // Re-recording replaces the clone and removes the old voice upstream.
    const replaced = await request(app)
      .post("/api/voice/clone")
      .set(auth())
      .field("consent", "true")
      .attach("samples", Buffer.from("audio-3"), { filename: "three.m4a", contentType: "audio/mp4" });
    expect(replaced.body.clone.voiceId).toBe("voice_2");
    expect(calls.some((c) => c.init?.method === "DELETE" && c.url.endsWith("/voices/voice_1"))).toBe(true);

    const deleted = await request(app).delete("/api/voice/clone").set(auth());
    expect(deleted.status).toBe(204);
    expect(calls.some((c) => c.init?.method === "DELETE" && c.url.endsWith("/voices/voice_2"))).toBe(true);
    const after = await request(app).get("/api/voice/clone").set(auth());
    expect(after.body.clone).toBeNull();
  });

  it("returns 409 when asked to speak in a clone that doesn't exist", async () => {
    const res = await request(app).post("/api/voice/speak").set(auth()).send({ text: "hi", voice: "clone" });
    expect(res.status).toBe(409);
  });

  it("surfaces ElevenLabs failures as 502", async () => {
    stubElevenLabs(() => new Response("quota exceeded", { status: 401 }));
    const res = await request(app)
      .post("/api/voice/clone")
      .set(auth())
      .field("consent", "true")
      .attach("samples", Buffer.from("audio"), { filename: "a.m4a", contentType: "audio/mp4" });
    expect(res.status).toBe(502);
    expect(res.body.error).toContain("quota exceeded");
  });
});
