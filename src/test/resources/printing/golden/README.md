# Golden printer bytes

These files are the legacy backend's output for fixed inputs (legacy commit `4a4a7a7`,
`src/services/printing`). `EscPosBuilderTest` and `ReceiptWriterTest` replay the same steps and
compare byte for byte. A difference from these files is either a bug or an intentional change
recorded in the test that expects it.

To produce them again, copy the legacy `escposBuilder.ts`, `textEncoding.ts` and `receiptLines.ts`
into `./legacy` (add `.ts` to their relative imports), save the script below as `reference.ts` and
run `node --experimental-transform-types reference.ts <out-dir>` (Node 22).

```ts
import { writeFileSync } from "node:fs";
import { EscPosBuilder, MARGIN_DOTS, PRINT_AREA_DOTS } from "./legacy/escposBuilder.ts";
import { ReceiptWriter, toEscPos } from "./legacy/receiptLines.ts";

const out = process.argv[2];

function commands(charset: "ascii" | "latin") {
  const b = new EscPosBuilder({ charset, codePage: 16 });
  b.init().setPrintArea(MARGIN_DOTS, PRINT_AREA_DOTS)
    .align("center").bold(true).size(2, 2).line("CAFÉ CRÈME — №1")
    .size(1, 1).bold(false).align("right").line("Ünïcode ß œ € …")
    .align("left").invert(true).text("tab\there\u001bnope").line()
    .invert(false).size(8, 1).line("big").size(3, 8)
    .feed(2).cut(0).cut(66);
  return b.build();
}
writeFileSync(`${out}/commands-ascii.bin`, commands("ascii"));
writeFileSync(`${out}/commands-windows-1252.bin`, commands("latin"));

function layout(charset: "ascii" | "latin") {
  const w = new ReceiptWriter(charset);
  w.bar("PICKUP", { invert: true, bold: true, tall: true, wide: true })
    .line("Crème Brûlée Café", { align: "center", bold: true })
    .rule()
    .row("2x Spicy Chicken Sandwich with extra pickles and a very long name", "$25.98")
    .row("1x Fries", "$3.50", {}, "   ")
    .row("Total", "$29.48", { bold: true, wide: true })
    .wrap("Note: please ring the doorbell twice and leave the bag by the blue door", {}, "  > ", "    ")
    .wrap("Short note", {}, "  > ")
    .line("x".repeat(60))
    .rule("=");
  return toEscPos(w.lines, { charset, codePage: 16 });
}
writeFileSync(`${out}/layout-ascii.bin`, layout("ascii"));
writeFileSync(`${out}/layout-windows-1252.bin`, layout("latin"));
```
