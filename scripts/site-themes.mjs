// Writes the website themes' values that emails need, so an email looks like its restaurant's site:
//   node scripts/site-themes.mjs <checkout of dishpatch-storefront>
// The storefront's theme files are the one place these values are kept. CI runs this against the
// storefront's main and fails when what is committed here is out of date. A new theme needs its file
// in the storefront and one run of this script. Needs Node 22.18 or later, which reads TypeScript.
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";

const storefront = process.argv[2];
if (!storefront) {
  console.error("Usage: node scripts/site-themes.mjs <checkout of dishpatch-storefront>");
  process.exit(2);
}
const folder = path.resolve(storefront, "src/storefront/theme");
const load = (file) => import(pathToFileURL(path.join(folder, file)).href);
const { colourAsText, withBrandColour } = await load("contrast.ts");

/** An email is 600 pixels wide. */
const WIDTH = 600;

/** A see-through color over a solid one, for mail programs that know only solid colors. */
function solid(color, under) {
  if (color.length === 7) return color.toUpperCase();
  const share = Number.parseInt(color.slice(7, 9), 16) / 255;
  const channel = (hex, i) => Number.parseInt(hex.slice(i, i + 2), 16);
  return `#${[1, 3, 5]
    .map((i) => Math.round(channel(under, i) + (channel(color, i) - channel(under, i)) * share))
    .map((value) => value.toString(16).padStart(2, "0"))
    .join("")}`.toUpperCase();
}

/**
 * Mail programs without the theme's font show the next one: one every phone and computer has, of
 * the same kind. A theme's heading fonts that come in one heavy weight call it 400, which would
 * leave the replacement thin, so those ask for bold. Where the theme's font does load, the layout's
 * font-synthesis keeps it from being thickened.
 */
const families = (stack) => {
  const names = stack.split(",").map((name) => name.trim());
  const serif = names.at(-1) === "serif";
  return [
    ...names.slice(0, -1).map((name) => name.replace(/^['"]|['"]$/g, "")).map((name) => `'${name}'`),
    ...(serif ? ["Georgia", "'Times New Roman'", "serif"] : ["Helvetica", "Arial", "sans-serif"]),
  ].join(", ");
};
const weight = ({ family, weight: own }) =>
  own === "400" && !family.includes("Variable") ? "700" : own;

/**
 * The patterned band some themes have above the header and the footer, as colored cells: each row's
 * pattern of roles ("pri") and colors, repeated over that many cells. Mail programs draw no CSS
 * patterns.
 */
function band(top, bottom) {
  if (!top) return undefined;
  const { background } = top;
  const height = Number.parseInt(top.height, 10);
  const colors = [...background.matchAll(/var\(--sf-(\w+)\)|#[0-9a-f]{6}\b/gi)].map(
    ([color, role]) => role ?? color.toUpperCase(),
  );
  const drawn = (pattern, cell, of = height, rounded = false) => ({
    height: of,
    rounded,
    bottom: Boolean(bottom),
    cells: Math.round(WIDTH / cell),
    pattern,
  });
  if (background.startsWith("repeating-linear-gradient"))
    return drawn([colors], Number(/0 (\d+)px/.exec(background)[1]));
  if (background.startsWith("repeating-conic-gradient"))
    return drawn([colors, [...colors].reverse()], 20, height / 2);
  // Hanging points and scallops: rounded cells.
  if (background.startsWith("conic-gradient")) return drawn([colors], 20, height, true);
  if (background.startsWith("radial-gradient")) return drawn([colors.slice(0, 1)], 26, height, true);
  // A drawing: its main color, as one line.
  const file = /url\(([^)]+)\)/.exec(background)[1];
  const drawing = fs.readFileSync(path.join(storefront, "public", file), "utf8");
  return drawn([[/<rect[^>]+fill="(#[0-9a-f]{6})"/i.exec(drawing)[1].toUpperCase()]], WIDTH, 10);
}

const themes = {};
/** What the site makes of some restaurants' own colors, for the test of the same rule in Java. */
const brandColors = {};
for (const file of fs.readdirSync(path.join(folder, "data")).sort()) {
  const [theme] = Object.values(await load(`data/${file}`));
  const palette = theme[theme.mode];
  const { display } = theme.type;
  const id = theme.id.toUpperCase();
  const roles = Object.fromEntries(
    ["bg", "alt", "card", "ink", "mut", "pri", "on", "acc"].map((role) => [role, palette[role].toUpperCase()]),
  );
  themes[id] = {
    mode: theme.mode,
    colors: { ...roles, line: solid(palette.line, palette.card) },
    heading: {
      family: families(display.family),
      weight: weight(display),
      style: display.style ?? "normal",
      stretch: display.stretch ?? "normal",
      transform: display.transform ?? "none",
      tracking: display.tracking,
    },
    body: families(theme.type.body),
    corners: { card: theme.radius.base, button: theme.radius.button },
    button: {
      transform: theme.button?.transform ?? "none",
      tracking: theme.button?.tracking ?? "normal",
    },
    band: band(theme.decor.top, theme.decor.bottom),
  };
  brandColors[id] = ["", "#c2380f", "#ffe27a", "#1b64be", "#7fd13b", "#000000", "#ffffff"].map((brand) => {
    const { palette: own } = withBrandColour(palette, brand || undefined);
    return { brand, pri: own.pri.toUpperCase(), on: own.on.toUpperCase(), text: colourAsText(own.pri, own) };
  });
}

const write = (file, value) =>
  fs.writeFileSync(new URL(`../src/${file}`, import.meta.url), `${JSON.stringify(value, null, 2)}\n`);
write("main/resources/mail/site-themes.json", themes);
write("test/resources/mail/brand-colors.json", brandColors);
console.log(`${Object.keys(themes).length} themes written`);
