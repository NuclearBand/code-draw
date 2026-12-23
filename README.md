# Code Draw

Vector drawings right over your code, in Rider and other JetBrains IDEs (2026.2+). [По-русски](README.ru.md)

![Drawings over code](docs/screenshot.png)

Circle a condition, put a brace next to a block, point an arrow at a suspicious line. Drawings are tied to symbols:
they scale with the editor font, move together with the code and are kept next to it, `Foo.cs` → `Foo.cs.draw`.
Coding agents can draw too and see what you have drawn, see [For agents](#for-agents).

![A diagram next to the algorithm](docs/screenshot-diagram.png)

![Drawings scale with the editor font](docs/screenshot-zoom.png)

## Install

Settings → Plugins → Marketplace → [**Code Draw**](https://plugins.jetbrains.com/plugin/37620).

Or straight from GitHub, with updates: Settings → Plugins → ⚙ → Manage Plugin Repositories, add the address below and find Code Draw
in the Marketplace tab.

```
https://raw.githubusercontent.com/NuclearBand/code-draw/main/updatePlugins.xml
```

Or with one command while the IDE is closed (`idea` for IntelliJ IDEA). It does not save the address, for updates add it as above:

```bash
rider installPlugins io.github.tr0st.codedraw https://raw.githubusercontent.com/NuclearBand/code-draw/main/updatePlugins.xml
```

Or download `code-draw-<version>.zip` from [releases](https://github.com/NuclearBand/code-draw/releases) and choose
⚙ → Install Plugin from Disk.

## Drawing

`Alt+Shift+D` (or Tools → Draw over Code) turns the drawing mode on and shows a toolbar above the code.

| Tool | Keys | |
|---|---|---|
| Select | `V` `1` | select, move, resize; drag a frame to select several |
| Rectangle, Diamond, Ellipse | `R` `2`, `D` `3`, `O` `4` | |
| Arrow, Line | `A` `5`, `L` `6` | an arrow sticks to a shape and follows it; pull the middle point to bend |
| Freehand | `P` `7` | |
| Text | `T` `8` | or double click an empty place |
| Curly Brace | `B` `9` | drag along the lines; downwards it points to the right, upwards to the left; pull the tip to move it. Its text stands at the tip |
| Speech Bubble | `C` | drag the end of the tail to what you talk about |
| Eraser | `E` `0` | |

- The round handle turns the selected figures, `Shift` keeps to steps of 15°. `Ctrl+←` and `Ctrl+→` do the same from the keyboard.
- Double click a figure or press `Enter` to edit its text, font, colors and link. Text size is in code lines: 2 is exactly two lines.
- The toolbar has color, fill and style: width, dashes, sloppiness, corners, hachure, arrowheads, opacity.
  They apply to the selected figures and to those drawn later.
- `Shift` keeps angles and squares even, or adds to the selection. `Ctrl` does not attach an arrow. `Alt` while moving makes a copy.
- `Ctrl+C/X/V`, `Ctrl+D`, `Ctrl+A`, `Delete`, arrow keys (5 steps with `Shift`), `Ctrl+]` and `Ctrl+[` to reorder.
- `Q` keeps the tool after drawing. `Esc` clears the selection, then leaves the mode. `Ctrl+Z` is shared with the code.

### Links

![A map of a feature: every box opens its code](docs/screenshot-links.png)

A click on a link opens the file at the line. In the drawing mode use `Ctrl+Click`.

- In a text: `../Billing/Discount.cs:42` or `[title](../Billing/Discount.cs:42)`.
- On any figure: the last field of its dialog. Such a figure has a small ↗ nearby.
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
