/**
 * demo.ts — first light on a real mug, and the "Kritikern" film scene, from this computer.
 *
 *   bun run src/demo.ts        (uses BOT_TOKEN from .env; nothing else)
 *
 * In Bubble, open the chat with the bot (with the mug attached) and send /start.
 * Buttons: a test face, each of the six demo steps, "Play all" (one step every few seconds),
 * battery/temperature, and clear. Values in the demo are made up — never real glucose.
 */
// @ts-ignore — bundled SDK, no type declarations
import { BotManager, InlineKeyBoard } from "../sdk/Bot_0.2.js";
// @ts-ignore
import PixelMug from "../sdk/DeviceSDK_PixelMug_0.1.ts";
import { readFileSync } from "node:fs";
import { join } from "node:path";

const token = process.env.BOT_TOKEN;
if (!token) throw new Error("BOT_TOKEN missing in .env");
const STEP_MS = Number(process.env.DEMO_STEP_MS ?? 6000);

const CDN = "https://cdn.jsdelivr.net/gh/TommyEneroth/pixelmug-glucose-bot@main";
const DEMO_DIR = join(import.meta.dir, "..", "android", "app", "build", "demo");

/** Upload a local GIF to litterbox (1 h) — the same host the Android app uses for graphs. */
async function litterbox(path: string): Promise<string> {
  const form = new FormData();
  form.append("reqtype", "fileupload");
  form.append("time", "1h");
  form.append("fileToUpload", new Blob([readFileSync(path)], { type: "image/gif" }), "demo.gif");
  const r = await fetch("https://litterbox.catbox.moe/resources/internals/api.php", {
    method: "POST", body: form, headers: { "User-Agent": "GlukosMugg/1.0" },
  });
  const url = (await r.text()).trim();
  if (!url.startsWith("http")) throw new Error(`upload failed: ${url.slice(0, 80)}`);
  return url;
}

type Step = { label: string; url: () => Promise<string> };
let warnUrl: string | null = null, recUrl: string | null = null;
const STEPS: Step[] = [
  { label: "1 Glad", url: async () => `${CDN}/packs/emoji-dark/happy.gif` },
  { label: "2 Orolig", url: async () => `${CDN}/packs/emoji-dark/worried.gif` },
  { label: "3 Panik", url: async () => `${CDN}/packs/emoji-dark/panic.gif` },
  { label: "4 Varning", url: async () => (warnUrl ??= await litterbox(join(DEMO_DIR, "warning_mmol.gif"))) },
  { label: "5 Åter i mål", url: async () => (recUrl ??= await litterbox(join(DEMO_DIR, "recovered_mmol.gif"))) },
  { label: "6 Glad igen", url: async () => `${CDN}/packs/emoji-dark/happy.gif` },
];

const bot = new BotManager(token);
const mug = new PixelMug();
// The SDK's device class says "PixelMug" (the P1). The S1 series registers as "PixelMugS1",
// and Bubble only offers mugs whose model matches the bot's slot — so set it before binding.
Object.defineProperty(mug, "talId", { value: process.env.MUG_TAL_ID ?? "PixelMugS1" });
bot.bindDevices(mug);
bot.setMyCommands([{ command: "start", description: "Testa muggen / demoläge" }, { command: "link", description: "Koppla muggen" }]);

async function show(chat: any, url: string) {
  const r = await fetch(url);
  if (!r.ok) throw new Error(`GIF ${r.status}: ${url}`);
  const size = (await r.arrayBuffer()).byteLength;
  return bot.setDevMessage(chat, mug, {
    method: "talPlayGif",
    params: { gifContent: { size, type: "image/gif", url } },
  });
}

function panel() {
  const kb = new InlineKeyBoard("Muggtest och demoläge");
  kb.text("Testansikte", "test");
  kb.row();
  STEPS.slice(0, 3).forEach((s, i) => kb.text(s.label, `step${i}`));
  kb.row();
  STEPS.slice(3).forEach((s, i) => kb.text(s.label, `step${i + 3}`));
  kb.row();
  kb.text("▶ Spela upp allt", "all");
  kb.row();
  kb.text("Batteri", "battery").text("Temperatur", "temp").text("Rensa", "clear");
  return kb;
}

let playing = false;
bot.on(async (ctx: any) => {
  if (ctx?.rpc?.notify?.length) return;
  const content = ctx?.message?.content;
  if (content === "/start" || content === "/link") {
    console.log("chat:", JSON.stringify(ctx.chat), "from:", JSON.stringify(ctx.from ?? ctx.message?.from));
    // the mug has to be linked to this chat before the bot may drive it
    await bot.sendBindDeviceMessage(ctx.chat, (ctx.from ?? ctx.message?.from)?.id, 38,
      "Koppla muggen till GlucoseVU", "Link Devices");
    if (content === "/start") await bot.sendMessage(ctx.chat, panel());
    return;
  }
  const cb = String(ctx?.callback?.value ?? "");
  if (!cb) return;
  const chat = ctx.chat;
  try {
    if (cb === "test") {
      const res = await show(chat, `${CDN}/packs/emoji-dark/happy.gif`);
      console.log("test face:", JSON.stringify(res));
      await bot.sendMessage(chat, "Testansiktet skickat 🙂");
    } else if (cb.startsWith("step")) {
      const s = STEPS[Number(cb.slice(4))];
      if (!s) return;
      await show(chat, await s.url());
      await bot.sendMessage(chat, `Steg ${s.label}`);
    } else if (cb === "all") {
      if (playing) return;
      playing = true;
      for (const s of STEPS) {
        await show(chat, await s.url());
        console.log("step", s.label);
        await new Promise((r) => setTimeout(r, STEP_MS));
      }
      playing = false;
      await bot.sendMessage(chat, "Demon klar.");
    } else if (cb === "battery") {
      const res = await bot.setDevMessage(chat, mug, mug.rpc.talGetBatteryLevel());
      await bot.sendMessage(chat, `Batteri: ${JSON.stringify(res?.value ?? res)}`);
    } else if (cb === "temp") {
      const res = await bot.setDevMessage(chat, mug, mug.rpc.talGetCupTemperature());
      await bot.sendMessage(chat, `Temperatur: ${JSON.stringify(res?.value ?? res)}`);
    } else if (cb === "clear") {
      await bot.setDevMessage(chat, mug, mug.rpc.talReturn2Home());
      await bot.sendMessage(chat, "Skärmen rensad.");
    }
  } catch (e: any) {
    playing = false;
    console.error("error:", e?.message ?? e);
    await bot.sendMessage(chat, `Fel: ${e?.message ?? e}`);
  }
});

bot.start();
console.log("demo bot running — send /start to the bot in Bubble");
