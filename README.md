<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/hero-dark.svg">
    <img alt="Cellar, a spreadsheet engine in plain Java. Changing the price recalculates revenue, margin and status, one level at a time." src="docs/assets/hero-light.svg" width="100%">
  </picture>
</p>

<p align="center">
  <a href="https://github.com/loadingscreen78/Java/actions/workflows/build.yml"><img alt="build" src="https://github.com/loadingscreen78/Java/actions/workflows/build.yml/badge.svg"></a>
  <img alt="Java 21 or newer" src="https://img.shields.io/badge/java-21%2B-1c1b18?style=flat-square">
  <img alt="Runtime dependencies: none" src="https://img.shields.io/badge/runtime%20dependencies-none-1c1b18?style=flat-square">
  <img alt="63 tests" src="https://img.shields.io/badge/tests-63-1c1b18?style=flat-square">
  <a href="LICENSE"><img alt="MIT licence" src="https://img.shields.io/badge/license-MIT-e0531f?style=flat-square"></a>
</p>

Cellar is a small spreadsheet you start with one `java -jar`. The interesting part is underneath: a formula
language with its own lexer and Pratt parser, a dependency graph that knows who reads whom, and a
recalculation pass that uses Tarjan's algorithm to evaluate exactly the cells an edit can reach, in order,
once each, and to name circular references instead of choking on them. The front end is hand-written HTML,
CSS and JavaScript served by the JDK's own HTTP server, and every open tab stays in step over server-sent
events.

Nothing is pulled in at runtime. JUnit is the only thing Maven downloads, and only to run the tests.

<p align="center">
  <img src="docs/assets/demo.gif" width="100%" alt="The price in J4 changes from 3.4 to 3.9 and the edit ripples through revenue, margin and the totals in dependency order. Selecting E16 draws arrows from the two cells it reads. Typing =AV suggests AVERAGE, and dragging across D4:D10 writes the range into the formula.">
</p>

## Run it

You need JDK 21 or newer. The Maven wrapper fetches Maven on its own.

```bash
git clone https://github.com/loadingscreen78/Java.git cellar
cd cellar
./mvnw package                        # on Windows: mvnw.cmd package
java -jar target/cellar.jar --open
```

That opens <http://localhost:7070> on a sample sheet: one week of a coffee cart's sales. Change the price in
J4 and watch the sheet move.

| Option | |
| --- | --- |
| `--port 7070` | Port to listen on. `$PORT` works as well. |
| `--host 127.0.0.1` | Interface to bind. Anything but loopback lets your network edit the sheet. |
| `--data cellar-data/sheet.json` | Where the sheet is saved. |
| `--memory` | Save nothing. |
| `--open` | Open a browser tab once the server is up. |

No Maven at all? It compiles with plain `javac`:

```bash
javac -d out $(find src/main/java -name '*.java')
java -cp "out:src/main/resources" cellar.App        # on Windows, use ; instead of :
```

## What it does

- **Formulas** with 38 functions from `SUM` to `VLOOKUP`, ranges, `$`-anchored references, percentages,
  `&` for joining text, and comparisons that forgive float noise: `=0.1+0.2=0.3` is `TRUE`.
- **Point and click.** While writing a formula, click a cell to insert it or drag to insert a range. Each
  reference gets its own colour in the formula bar and a box of the same colour on the grid.
- **Autocomplete and argument hints**, with the argument you are on underlined.
- **Trace arrows.** Select a formula and arrows draw in from every cell it reads, while dashed outlines mark
  the cells that read it.
- **A visible recalculation.** Changed cells flash in dependency order, one level at a time, and the status
  bar says how many cells and levels moved and how long it took.
- **Errors that explain themselves**: `#DIV/0!`, `#REF!`, `#NAME?`, `#VALUE!`, `#N/A`, `#NUM!`, and
  `#CYCLE!` with the actual loop, such as `L1 → M1 → N1 → L1`.
- **Copy, cut, paste, fill down and fill right**, shifting relative references and keeping `$` anchors.
- **Undo and redo** of whole actions, whether that is one cell, a paste of a hundred, or resetting the sheet.
- **Live sync.** Open the sheet in two windows and an edit in one ripples through the other.
- Light and dark themes, a formulas view, resizable columns, text that runs over empty neighbours, sum and
  average of the selection, and CSV export.

<p align="center">
  <img src="docs/assets/screenshot-light.png" width="49%" alt="Light theme. E16 is selected; a blue arrow comes from E12 and a green one from J7. The inspector shows the value, the formula, the cells it reads and feeds, and where it fell in the last recalculation.">
  <img src="docs/assets/screenshot-dark.png" width="49%" alt="The same view in the dark theme.">
</p>

## How it works

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/pipeline-dark.svg">
  <img alt="An edit goes from the browser to the lexer, the parser, the dependency graph, Tarjan's algorithm and the evaluator, and is then broadcast to every tab." src="docs/assets/pipeline-light.svg" width="100%">
</picture>

### Parsing

`Lexer` turns formula text into tokens that remember where they came from. That is how an error can say
*column 7*, and how copy and paste rewrite references without disturbing your spacing or the inside of a
string. `Parser` is a Pratt parser: every operator has a left and a right binding power, so precedence and
associativity sit in one table instead of a ladder of recursive methods.

| Binds | Operators | |
| --- | --- | --- |
| loosest | `=` `<>` `<` `<=` `>` `>=` | |
| | `&` | joins text |
| | `+` `-` | |
| | `*` `/` | |
| | unary `-` | `-2^2` is `-4`, as in mathematics |
| | `^` | right-associative: `2^3^2` is `512` |
| tightest | postfix `%` | `50%` is `0.5` |

The result is a tree of records under a sealed `Expr` interface. `Value` is sealed as well, so the compiler
checks every `switch` over either for missing cases. Function names and argument counts are checked while
parsing, so `=ROUND(1,2,3)` is rejected the moment you enter it, not when it first runs.

### The dependency graph

Each formula is reduced to the set of cells it reads. `DependencyGraph` keeps those edges in both
directions, so "what does E16 read?" and "what has to change when J4 does?" are each a single lookup.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/wave-dark.svg">
  <img alt="Editing J4 recalculates 22 downstream cells in six levels, in dependency order." src="docs/assets/wave-light.svg" width="100%">
</picture>

An edit collects everything downstream of the cells that changed and hands that set to `Tarjan`, which
splits it into strongly connected components. Tarjan's algorithm emits components in reverse topological
order; reversed, that is an evaluation order in which every cell comes after the cells it reads. Nothing is
evaluated twice and nothing is evaluated early. The implementation is iterative, so a 20,000-cell chain
(there is a test for it) never touches the call stack. Each cell's depth in that order goes to the browser,
and it is what the ripple animation draws.

On a laptop with a warm JVM, the edit in the picture above, 22 cells across six levels, takes a median of
about 60 µs inside the engine and under a millisecond as a round trip over HTTP.

### Cycles

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/cycle-dark.svg">
  <img alt="Three cells that read each other in a loop are all marked #CYCLE!, and the message names the loop." src="docs/assets/cycle-light.svg" width="100%">
</picture>

A component with more than one cell, or a cell that reads itself, is a loop. Its cells get `#CYCLE!` with a
message naming the shortest way back to themselves, found by a breadth-first search inside the component.
Cells downstream of the loop inherit the error. Break any link and the next edit recovers all of them,
because the component stops being one.

### Evaluation

`Evaluator` walks the tree with a pattern-matching `switch`. Inside a formula, errors travel as exceptions
and turn back into values at the cell boundary, which keeps the function library short: `Coerce.number(v)`
either returns a double or throws the right `#VALUE!`. `IF` and `IFERROR` evaluate only the branch they need.
Single references behave like ranges, so `=SUM(A1, A2)` skips blanks and text exactly as `=SUM(A1:A2)`
does, and sums use Kahan summation so that a long column of cents adds up to what it should.

### The server

`CellarServer` runs on `com.sun.net.httpserver` with a virtual thread per request, which makes long-lived
event streams close to free. An edit is a JSON `POST`; the response lists every recalculated cell with its
depth, and the same payload goes out to every other open tab over `/api/events`. The sheet is saved, debounced
and atomically, as a small JSON file with one cell per line, so it diffs cleanly.

It is a local tool and behaves like one. It binds to loopback by default, ignores requests whose `Host` is
not local (which stops DNS rebinding), accepts writes only as JSON from its own origin (which stops
cross-site forms), serves the page with a strict Content-Security-Policy, and defuses text that another
spreadsheet would execute when you export CSV.

## Writing in cells

Type a number, some text, or `TRUE`/`FALSE`. `1,240.5` and `12%` are numbers; a leading `'` forces text,
so `'0042` keeps its zeros. Anything that starts with `=` is a formula.

<details>
<summary><b>All 38 functions</b></summary>
<br>

**Math**

| Function | What it does |
| --- | --- |
| `SUM(value, …)` | Adds numbers. Text and blanks inside ranges are skipped. |
| `PRODUCT(value, …)` | Multiplies numbers together. |
| `ROUND(number, [digits])` | Rounds half away from zero. Negative digits round to tens, hundreds and so on. |
| `ABS(number)` | The number without its sign. |
| `SQRT(number)` | The positive square root. |
| `POWER(base, exponent)` | Raises a number to a power, like `^`. |
| `MOD(number, divisor)` | The remainder after division. It takes the sign of the divisor. |
| `INT(number)` | Rounds down to the nearest whole number. |
| `PI()` | The constant π to fifteen digits. |

**Statistics**

| Function | What it does |
| --- | --- |
| `AVERAGE(value, …)` | The arithmetic mean. |
| `MIN(value, …)` | The smallest number, or 0 if there are none. |
| `MAX(value, …)` | The largest number, or 0 if there are none. |
| `MEDIAN(value, …)` | The middle number once sorted. |
| `COUNT(value, …)` | How many values are numbers. |
| `COUNTA(value, …)` | How many values are not blank. |
| `COUNTIF(range, criterion)` | Counts cells that match, such as `">100"`, `"busy"` or `"b*"`. |
| `SUMIF(range, criterion, [sum_range])` | Adds the cells whose neighbours in the first range match. |

**Logic**

| Function | What it does |
| --- | --- |
| `IF(condition, then, [otherwise])` | Chooses between two values. Only the chosen branch is evaluated. |
| `AND(condition, …)` | TRUE when every condition is TRUE. |
| `OR(condition, …)` | TRUE when any condition is TRUE. |
| `NOT(condition)` | Flips TRUE and FALSE. |
| `IFERROR(value, fallback)` | The value, or the fallback if the value is any error. |
| `ISBLANK(value)` | TRUE for an empty cell. |
| `ISNUMBER(value)` | TRUE for a number. |
| `ISTEXT(value)` | TRUE for text. |
| `ISERROR(value)` | TRUE for any error value. |

**Text**

| Function | What it does |
| --- | --- |
| `CONCAT(text, …)` | Joins values into one piece of text. |
| `LEN(text)` | The number of characters. |
| `UPPER(text)` | Capital letters. |
| `LOWER(text)` | Small letters. |
| `TRIM(text)` | Removes outer spaces and squeezes runs of spaces. |
| `LEFT(text, [count])` | The first characters. |
| `RIGHT(text, [count])` | The last characters. |
| `MID(text, start, count)` | Characters from the middle, counting from 1. |
| `REPT(text, times)` | Repeats text. Handy for in-cell bar charts. |

**Lookup**

| Function | What it does |
| --- | --- |
| `INDEX(range, row, [column])` | The value at a position inside a range, counting from 1. |
| `MATCH(value, range, [type])` | Where a value sits in a row or column. Type 0 is exact; 1 and -1 search sorted data. |
| `VLOOKUP(value, range, column, [approximate])` | Finds a row by its first column and returns another column. Pass FALSE for an exact match. |

</details>

## Keyboard

| | |
| --- | --- |
| Move · extend · jump to the edge of the data | arrows · <kbd>Shift</kbd> + arrows · <kbd>Ctrl</kbd> + arrows |
| Edit · replace | <kbd>Enter</kbd> or <kbd>F2</kbd> · just type |
| Commit and move · cancel | <kbd>Enter</kbd>, <kbd>Tab</kbd> (<kbd>Shift</kbd> reverses) · <kbd>Esc</kbd> |
| Accept a suggestion | <kbd>Tab</kbd> or <kbd>Enter</kbd> |
| Undo · redo | <kbd>Ctrl</kbd> <kbd>Z</kbd> · <kbd>Ctrl</kbd> <kbd>Y</kbd> |
| Copy · cut · paste | <kbd>Ctrl</kbd> <kbd>C</kbd> · <kbd>Ctrl</kbd> <kbd>X</kbd> · <kbd>Ctrl</kbd> <kbd>V</kbd> |
| Fill down · fill right | <kbd>Ctrl</kbd> <kbd>D</kbd> · <kbd>Ctrl</kbd> <kbd>R</kbd> |
| Clear · select all | <kbd>Delete</kbd> · <kbd>Ctrl</kbd> <kbd>A</kbd> |
| Show formulas | <kbd>Ctrl</kbd> <kbd>`</kbd> |

## HTTP API

| | |
| --- | --- |
| `GET /api/sheet` | Every cell: raw input, displayed value, kind, references, and any error message. |
| `POST /api/cells` | `{"edits": [{"ref": "B4", "raw": "=A4*2", "from": "A3"}]}`, applied as one undoable action. `from` shifts the formula's references as a paste would. |
| `POST /api/undo` · `POST /api/redo` | One action back or forward. |
| `POST /api/reset` | Puts the sample sheet back, undoably. |
| `GET /api/events` | Server-sent events: `change` after every edit, `presence` when tabs come and go. |
| `GET /api/functions` | The function reference the inspector shows. |
| `GET /api/export.csv` | Values as CSV. |

```bash
curl -s localhost:7070/api/cells -H 'Content-Type: application/json' \
     -d '{"edits":[{"ref":"J4","raw":"3.9"}]}'
```

## Layout

```
src/main/java/cellar
├── App.java            entry point and options
├── core/               CellAddress, Value, ErrorCode
├── formula/            Lexer, Parser, Expr, Evaluator, Functions, References
├── engine/             Sheet, DependencyGraph, Tarjan, History, Cell
└── server/             CellarServer, EventHub, SheetStore, StaticFiles, Json
src/main/resources
├── web/                index.html, app.css, app.js: the whole front end, no build step
└── samples/            the coffee-cart sheet
src/test/java/cellar    63 tests: parsing, functions, recalculation, cycles, JSON, HTTP
```

Run the tests with `./mvnw test`.

## On the design

The interface tries to look like a tool rather than a landing page: warm paper, ink-coloured type, hairline
rules, and a single orange accent saved for what needs your eye, which is the selection, the recalculation
and the toggle that is on. IBM Plex Sans carries words, IBM Plex Mono carries anything you might compare down
a column, and Instrument Serif appears only in the wordmark and the inspector's cell name. The reference
colours are the only other hues, and they always mean the same thing: this box on the grid is that token in
the formula.

## Not yet

One sheet of 26 × 100 cells. No number formats or cell styles, no dates, no array formulas, and no charts
beyond what `REPT` can draw. Two people editing the same cell at the same moment is settled by whoever
writes last.

## License

[MIT](LICENSE)
