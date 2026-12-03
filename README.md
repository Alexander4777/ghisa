# Ghidra Dump Functions

An [OpenCode](https://opencode.ai) skill that analyses a binary with Ghidra in headless
mode, dumps **every function** it finds together with its decompiled C pseudocode, and then
explains what each function actually does.

Ask for it in plain language — *"decompile `/usr/bin/example` with Ghidra"* — and the agent
loads this skill, runs the dump, and returns a readable report with the pseudocode inline.

> The skill is the thin layer; the real work is done by
> [`scripts/dump_functions.sh`](scripts/dump_functions.sh) (orchestration) and
> [`scripts/DumpFunctions.java`](scripts/DumpFunctions.java) (the Ghidra post-script that
> walks the function manager and decompiles each function).

---

## Requirements

| Requirement | Notes |
| --- | --- |
| **Ghidra 12.x** | The post-script targets the Ghidra 12 API (`FunctionSignature`, `Function.getParentNamespace()`, …). Ghidra 11.x works after small API changes — see [`references/analyzeHeadless.md`](references/analyzeHeadless.md). |
| **JDK** | The minimum is whatever your Ghidra build requires. Check it in `<GHIDRA>/Ghidra/application.properties` (`application.java.min`). Ghidra 12.2 requires JDK 25. |
| **Bash + coreutils** | `grep`, `find`, `mktemp`, `sed` — used by the wrapper script. |
| **Disk space** | The Ghidra project is temporary, but the analysis can need a few GB of RAM on large binaries (`--max-memory`). |
| **Read access to the binary** | The file is imported into Ghidra; it is never modified. |

Verify the JDK before the first run:

```bash
grep application.java.min /opt/ghidra_12.2_PUBLIC/Ghidra/application.properties
java -version
```

---

## Installation

### As a project skill (recommended)

```bash
git clone https://github.com/Alexander4777/ghisa.git \
  .opencode/skills/ghidra-dump-functions
```

### As a global skill (available in every project)

```bash
git clone https://github.com/Alexander4777/ghisa.git \
  ~/.config/opencode/skills/ghidra-dump-functions
```

### Manual install

Copy the repository contents so that `SKILL.md` sits next to `scripts/` and `references/`:

```text
.opencode/skills/ghidra-dump-functions/
├── SKILL.md
├── README.md
├── scripts/
│   ├── dump_functions.sh
│   └── DumpFunctions.java
└── references/
    └── analyzeHeadless.md
```

After installing, reload OpenCode with `/reload`. The skill is advertised automatically
because its `description` states when it applies; you can also invoke it explicitly with
`@ghidra-dump-functions`.

> The `scripts/` directory **must** stay next to `SKILL.md` — the wrapper passes it to Ghidra
> via `-scriptPath` and Ghidra compiles `DumpFunctions.java` on the fly.

---

## Quick start

### Through OpenCode

1. Ask: *"decompile `/usr/bin/example` with Ghidra"*.
2. The agent loads this skill and asks you for the two things it never guesses:
   the path to `analyzeHeadless` and the path to the binary.
3. It runs the dump and returns a summary of the binary (format, language, number of
   functions) plus one entry per function with its pseudocode and an interpretation.

### Running the script directly

```bash
scripts/dump_functions.sh \
  --analyze-headless /opt/ghidra_12.2_PUBLIC/support/analyzeHeadless \
  --binary /path/to/binary \
  --output ./ghidra-dump
```

The wrapper prints what it is doing and a final summary:

```text
[i] Binario      : /path/to/binary
[i] Proyecto     : /tmp/ghidra-dump-XXXXXX/ghidra_dump
[i] Salida       : /path/to/ghidra-dump
[i] Timeout dec. : 60s
[i] Ghidra log   : /path/to/ghidra-dump/ghidra-analyze.log

[+] Analisis completado
    Funciones detectadas : 69
    Funciones decompiladas: 69
    Ficheros pseudocodigo : 69 (/path/to/ghidra-dump/pseudocode)
    Informe              : /path/to/ghidra-dump/functions.md
    JSON                 : /path/to/ghidra-dump/functions.json
```

Not sure of the exact command? Use `--dry-run` to print the `analyzeHeadless` invocation
without executing it.

---

## Options

`scripts/dump_functions.sh --help` lists the same table.

### Required

| Option | Description |
| --- | --- |
| `--analyze-headless <path>` | Path to the `analyzeHeadless` launcher. A `support/` directory or the Ghidra root is also accepted and resolved automatically. |
| `--binary <path>` | Binary to analyse (ELF, PE, Mach-O, firmware, `.so`, `.exe`, …). |

### Optional

| Option | Description | Default |
| --- | --- | --- |
| `--output <dir>` | Directory where the report is written. | `./ghidra-dump` |
| `--project-name <name>` | Name of the Ghidra project. | `ghidra_dump` |
| `--project-dir <dir>` | Where the Ghidra project lives. | temporary directory, removed on exit |
| `--timeout <secs>` | Decompilation timeout **per function**. | `60` |
| `--analysis-timeout <secs>` | Analysis timeout **per file**. | `600` |
| `--max-memory <size>` | JVM heap limit, e.g. `4G`. | Ghidra default |
| `--language <langID>` | Force the language, e.g. `x86:LE:64:default`. | auto-detected |
| `--cspec <cspecID>` | Force the compiler spec, e.g. `windows`. | auto-detected |
| `--loader <name>` | Force the loader, e.g. `PELoader`. | auto-detected |
| `--keep-project` | Keep the temporary Ghidra project (open it later in the GUI). | project deleted |
| `--no-persist` | Analyse in read-only mode; the project is never saved. | project saved then deleted |
| `--verbose` | Also write a detailed Ghidra script log. | off |
| `--dry-run` | Print the `analyzeHeadless` command and exit. | — |
| `-h`, `--help` | Show the built-in help. | — |

The script exits with `0` only when the report was generated; otherwise it returns the error
code and points you at `ghidra-analyze.log`.

---

## Generated outputs

Everything lands in the `--output` directory:

| File | Content |
| --- | --- |
| `functions.md` | The human-readable report: binary header, index of all functions, and for each one a metadata table (address, namespace, size, signature, callers, callees) followed by its pseudocode in a fenced `c` block. |
| `functions.json` | Machine-readable metadata for every function: `name`, `namespace`, `entry`, `size`, `signature`, `return_type`, `params`, `is_thunk`, `is_external`, `comment`, `callers`, `callees`, `decompiled`, `pseudocode_file`, `error`. Also carries the program header: `program`, `language`, `compiler_spec`, `executable_format`, `function_count`. |
| `pseudocode/<namespace>_<name>_<addr>.c` | One file per decompiled function, with a header comment (function, namespace, address, size, signature, calls) and the pseudocode below it. |
| `summary.txt` | One line per function: address, name, size and decompilation status. |
| `ghidra-analyze.log` | Full Ghidra log — the first place to look when something fails. |
| `ghidra-script.log` | Verbose script log, only with `--verbose`. |

The `callers`/`callees` relations are resolved after every function has been visited, so the
report shows how the functions fit together in the binary, not just isolated snippets.

---

## Example output

The examples below are a real run of this skill against `/usr/bin/true` (a small ELF,
program name `gnutrue`, Ghidra 12.2, JDK 26).

### `functions.md`

````markdown
# Function dump - gnutrue

- **Language**: `x86:LE:64:default`
- **Compiler spec**: `gcc`
- **Format**: `Executable and Linking Format (ELF)`
- **Functions**: 69

## Index

- [`_DT_INIT`](#_dt_init-00101000) - 0x00101000 (27 bytes)
- [`__cxa_finalize`](#__cxa_finalize-00101200) - 0x00101200 (10 bytes)
- [`abort`](#abort-00101210) - 0x00101210 (10 bytes)
- [`entry`](#entry-00101950) - 0x00101950 (38 bytes)
- [`FUN_00101980`](#fun_00101980-00101980) - 0x00101980 (34 bytes)

## entry

| Field | Value |
| --- | --- |
| Address | `0x00101950` |
| Namespace | `Global` |
| Size | 38 bytes |
| Signature | `undefined entry(void)` |
| Calls | __libc_start_main |

### Pseudocode

```c
void processEntry entry(undefined8 param_1,undefined8 param_2,undefined1 param_3)

{
  undefined1 auStack_8 [8];

  __libc_start_main(&LAB_001013f0,param_2,&param_3,0,0,param_1,auStack_8);
  do {
                    /* WARNING: Do nothing block with infinite loop */
  } while( true );
}
```
````

### `functions.json`

```json
{
  "program": "gnutrue",
  "language": "x86:LE:64:default",
  "compiler_spec": "gcc",
  "executable_format": "Executable and Linking Format (ELF)",
  "function_count": 69,
  "functions": [
    {
      "name": "_DT_INIT",
      "namespace": "Global",
      "entry": "0x00101000",
      "size": 27,
      "signature": "undefined _DT_INIT(void)",
      "return_type": "undefined",
      "params": [],
      "is_thunk": false,
      "is_external": false,
      "comment": null,
      "callers": [],
      "callees": ["__gmon_start__"],
      "decompiled": true,
      "pseudocode_file": "pseudocode/Global__DT_INIT_00101000.c",
      "error": null
    },
    {
      "name": "FUN_00101980",
      "namespace": "Global",
      "entry": "0x00101980",
      "size": 34,
      "signature": "undefined FUN_00101980(void)",
      "return_type": "undefined",
      "params": [],
      "is_thunk": false,
      "is_external": false,
      "comment": null,
      "callers": ["_FINI_0"],
      "callees": ["_ITM_deregisterTMCloneTable"],
      "decompiled": true,
      "pseudocode_file": "pseudocode/Global_FUN_00101980_00101980.c",
      "error": null
    }
  ]
}
```

### `summary.txt`

```text
Program : gnutrue
Language: x86:LE:64:default / gcc
Functions: 69

0x00101000  _DT_INIT  (27 bytes)
0x00101200  __cxa_finalize  (10 bytes)
0x00101210  abort  (10 bytes)
0x00101950  entry  (38 bytes)
0x00101980  FUN_00101980  (34 bytes)
```

### `pseudocode/Global_entry_00101950.c`

```c
/*
 * Function  : entry
 * Namespace : Global
 * Address   : 0x00101950
 * Size      : 38 bytes
 * Signature : undefined entry(void)
 * Calls     : __libc_start_main
 */


void processEntry entry(undefined8 param_1,undefined8 param_2,undefined1 param_3)

{
  undefined1 auStack_8 [8];

  __libc_start_main(&LAB_001013f0,param_2,&param_3,0,0,param_1,auStack_8);
  do {
                    /* WARNING: Do nothing block with infinite loop */
  } while( true );
}
```

---

## How the skill interprets the output

The dump is only the raw material. When the skill runs, the agent goes through every
function and writes a short dossier based **only** on the generated pseudocode:

- **Purpose** — what the function does.
- **Signature and parameters** — what it receives and returns, with inferred types.
- **Logic** — the algorithm in brief: loops, branches, validation, resources it frees.
- **Notable behaviour** — error paths, magic values, comparison strings, calls into libc or
  internal helpers, pointer and sensor usage.
- **Calls** — what it calls and what calls it.

Functions that failed to decompile are reported with the `error` field from the JSON
instead of being silently skipped, and trivial stubs (thunks, externals) are labelled as
such instead of being given a made-up explanation.

---

## License

This repository does not currently ship a `LICENSE` file.
