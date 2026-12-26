# Code Draw

Vector drawings right over your code, in Rider and other JetBrains IDEs (2026.2+). [По-русски](README.ru.md)

![Drawings over code](docs/screenshot.png)

Circle a condition, put a brace next to a block, point an arrow at a suspicious line. Drawings are tied to symbols:
they scale with the editor font, move together with the code and are kept next to it, `Foo.cs` → `Foo.cs.draw`.
Coding agents can draw too and see what you have drawn, see [For agents](#for-agents).

![Drawings scale with the editor font](docs/screenshot-zoom.png)

## Install

Settings → Plugins → ⚙ → Manage Plugin Repositories, add the address below, then find Code Draw in the Marketplace tab.
Updates come from there too.

```
https://raw.githubusercontent.com/NuclearBand/code-draw/main/updatePlugins.xml
```

Or with one command while the IDE is closed (`idea` for IntelliJ IDEA). It does not save the address, for updates add it as above:

```bash
rider installPlugins nuclearband.rocks.codedraw https://raw.githubusercontent.com/NuclearBand/code-draw/main/updatePlugins.xml
```

Or download `code-draw-<version>.zip` from [releases](https://github.com/NuclearBand/code-draw/releases) and choose
⚙ → Install Plugin from Disk.

## Drawing

The pencil in the bottom right corner of the editor shows and hides the drawing tools, `Alt+Shift+D` does the same.
The eye beside the pencil hides or shows all drawings in the current editor, even when the tools are folded away.
While drawings are hidden, you can edit the code. Picking a drawing tool shows them again.
The pin at the right keeps the tools above the code all the time: pick one, draw, click past the figures and go on typing.
The pencil folds them away and back. Uncheck Tools → Drawing Buttons in Editors to hide the corner buttons.
The eye then moves to the toolbar.
The panels and the keys are those of [Excalidraw](https://excalidraw.com), so there is little to learn if you know it.

![The drawing mode](docs/screenshot-diagram.png)

| Tool | Keys | |
|---|---|---|
| Hand | `H` | scroll the code; or drag with `Space` or the middle button pressed |
| Selection | `V` `1` | select, move, resize; drag a frame to select several |
| Rectangle, Diamond, Ellipse | `R` `2`, `D` `3`, `O` `4` | |
| Arrow, Line | `A` `5`, `L` `6` | drag or click twice; an arrow sticks to a shape and follows it; pull the middle point to bend |
| Draw | `P` `7` | |
| Text | `T` `8` | or double click an empty place |
| Eraser | `E` `0` | |
| Curly brace | `B` `9` | drag along the lines; downwards it points to the right, upwards to the left; pull the tip to move it. Its text stands at the tip |
| Speech bubble | `C` | drag the end of the tail to what you talk about |

- Double click a figure or press `Enter` to type a text right in it, a box grows with its text. `Esc` or a click beside finishes.
- The panel at the right has colors, fill, strokes, corners, arrowheads, font, opacity, layers and the link.
  It applies to the selected figures and to those drawn later. Text size is in code lines: L is exactly two lines.
- The round handle turns the selected figures, `Shift` keeps to steps of 15°. `Ctrl+←` and `Ctrl+→` do the same from the keyboard.
- `Shift` keeps angles and squares even, or adds to the selection. `Ctrl` does not attach an arrow. `Alt` while moving makes a copy.
- `Ctrl+C/X/V`, `Ctrl+D`, `Ctrl+A`, `Delete`, arrow keys (5 steps with `Shift`), `Ctrl+]` and `Ctrl+[` to reorder,
  `Shift+H` and `Shift+V` to flip, `Ctrl+Alt+C` and `Ctrl+Alt+V` for styles. The **?** button shows all the keys.
- `Q` keeps the tool after drawing. `Esc` goes back to the selection tool and clears the selection. `Ctrl+Z` is shared with the code.

### Links

![A map of a feature: every box opens its code](docs/screenshot-links.png)

A click on a link opens the file at the line. In the drawing mode use `Ctrl+Click`.

- In a text: `../Billing/Discount.cs:42` or `[title](../Billing/Discount.cs:42)`.
- On any figure: `Ctrl+K` or the link button of the panel. Such a figure has a small ↗ nearby.
- The quick way: **Copy Link for Drawing** in the context menu of the target line, then `Ctrl+V` in the drawing mode.

Paths are relative to the folder of the file with the drawing. The text of the target line is remembered,
so the link still leads to it when the line moves.

## For agents

The `code-draw` command lists, adds, edits and deletes drawings and renders the code with them to PNG, so an agent sees the result.
Changes appear in the open IDE by themselves. The skill downloads the command on the first use; it needs Java 17+.

**Claude Code**

```
/plugin marketplace add NuclearBand/code-draw
/plugin install code-draw@nuclearband
```

**Codex**

```bash
codex plugin marketplace add NuclearBand/code-draw
codex plugin add code-draw@nuclearband
```

**Any other agent or by hand:** take [the script](agents/code-draw/skills/code-draw/scripts/code-draw), put it in `PATH`
and run `code-draw help`. The skill itself is [SKILL.md](agents/code-draw/skills/code-draw/SKILL.md).

```bash
code-draw batch Player.cs <<'END'
add ellipse --id guard --around 14:/amount/ --color orange
add rect --id note --at 14:end+20 --text "Early exit" --font-size 2
add arrow --from-shape note --to-shape guard
END
code-draw render Player.cs --out player.png
```

## The `.draw` file

JSON with one figure per line, so diffs stay readable. A point looks like this:

```json
{"line":3,"col":80,"x":0.5,"y":0.5,"code":"return;"}
```

- `line` and `col` count from 1; the column may be past the line end;
- `x`, `y` are the place inside the symbol cell: (0, 0) is the top left corner, (1, 1) is the bottom right one;
- `code` is the text of the line, by which it is found if the code was edited without the plugin.

Files with turned figures or links have version 3, which Code Draw 0.2 does not open. The others stay readable for it.

A file that cannot be read, for example with a merge conflict, is never overwritten.
Unity makes `.meta` files for drawings inside `Assets`.

## Build

JDK 25 is needed.

```bash
./gradlew buildPlugin        # build/distributions/code-draw-<version>.zip
./gradlew test
./gradlew :cli:installDist   # cli/build/install/code-draw-cli/bin/code-draw
```

`./dev.sh` does the same on the Java bundled with an installed Rider.

- `core`: the format, geometry and painting shared by the plugin and the command;
- `cli`: the command;
- `src`: the plugin;
- `agents`: the skill for coding agents.

## License

[MIT](LICENSE)
