---
name: code-draw
description: Draw over code in the user's JetBrains IDE - boxes, arrows, notes and highlights tied to code lines - and read or edit what the user has drawn. Use when asked to draw, annotate, mark or explain code visually, or when a `.draw` file or a drawing over code is mentioned.
---

# Code Draw

Drawings of `Foo.cs` are kept next to it in `Foo.cs.draw` and shown over the code by the Code Draw IDE plugin.
Do not edit `.draw` files by hand, use the `scripts/code-draw` command from the directory of this skill
(called `code-draw` below). It needs Java 17+ and downloads itself on the first run. `code-draw help` describes everything.

1. `code-draw show FILE` lists what is already drawn. Do not delete or move figures of the user unless asked.
2. Draw with one `code-draw batch FILE`: it saves all commands or none. Give ids to figures that arrows refer to.
   Point at code by text (`--around 12:/amount/`, `--from 14:/return/`) rather than by counted columns.
   To explain a block of lines, use a brace with a text: `add brace --around 12-20 --text "checks"`.
   To refer to other code, use a link that opens by a click: `--text "see [checks](../Order.cs:42)"` or `--link ../Order.cs:42`.
3. Always check the result: `code-draw render FILE --out P.png --lines A-B`, then look at the picture.
   Notes must not cover code or each other: put them to the right of it, `--at LINE:end+10`.

To understand a drawing of the user, use `render` first: the picture tells more than coordinates.
Drawings follow their lines when the code is edited.
