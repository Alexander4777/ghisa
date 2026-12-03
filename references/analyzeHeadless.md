# analyzeHeadless - uso y notas de version

Resumen de la ayuda de `analyzeHeadless` (ver `README.md` en la raiz del repo) y
notas practicas para trabajar con el post-script de esta skill.

## Sintaxis

```
analyzeHeadless
       <project_location> <project_name>[/<folder_path>]
         | ghidra://<server>[:<port>]/<repository_name>[/<folder_path>]
       [[-import [<directory>|<file>]+] | [-process [<project_file>]]]
       [-preScript <ScriptName>]
       [-postScript <ScriptName>]
       [-scriptPath "<path1>[;<path2>...]"]
       [-propertiesPath "<path1>[;<path2>...]"]
       [-scriptlog <path to script log file>]
       [-log <path to log file>]
       [-overwrite]
       [-mirror]
       [-recursive]
       [-readOnly]
       [-deleteProject]
       [-noanalysis]
       [-processor <languageID>]
       [-cspec <compilerSpecID>]
       [-analysisTimeoutPerFile <timeout in seconds>]
       [-keystore <KeystorePath>]
       [-connect [<userID>]]
       [-p]
       [-commit ["<comment>"]]
       [-okToDelete]
       [-allowAllAccess]
       [-max-cpu <max cpu cores to use>]
       [-librarySearchPaths <path1>[;<path2>...]"]
       [-loader <desired loader name>]
       [-loader-<loader argument name> <loader argument value>]
```

## Opciones que usa esta skill

| Opcion | Uso en la skill |
| --- | --- |
| `<project_location> <project_name>` | Directorio temporal + nombre fijo `ghidra_dump` |
| `-import <binary>` | Importa y analiza el binario |
| `-postScript DumpFunctions.java <outdir> <timeout>` | Ejecuta el volcado tras el analisis |
| `-scriptPath <dir>` | Indica donde esta `DumpFunctions.java` |
| `-analysisTimeoutPerFile <seg>` | Limite de analisis por fichero |
| `-overwrite` | Permite reimportar el mismo fichero |
| `-log <fichero>` | Log completo de Ghidra |
| `-readOnly` | Modo `--no-persist`: no guarda el proyecto |
| `-processor` / `-cspec` | Forzar lenguaje y compilador |
| `-loader` | Forzar el loader (PE, ELF, ...) |
| `-scriptlog` | Log detallado de scripts (`--verbose`) |

## `-scriptPath` y el escape de `$`

El README de Ghidra dice:

> All uses of $GHIDRA_HOME or $USER_HOME in script path must be preceded by '\'

El `\` lo consume **la shell**, no Ghidra. Es decir, en un terminal:

```bash
analyzeHeadless ... -scriptPath "\$GHIDRA_HOME/Ghidra/Features/Base/ghidra_scripts"
```

la shell entrega a Ghidra la cadena `$GHIDRA_HOME/Ghidra/Features/Base/ghidra_scripts`
(sin barra), y Ghidra la expande internamente
(`generic.util.Path.fromPathString` -> `resolveGhidraHome` / `$USER_HOME`).

Como `dump_functions.sh` invoca `analyzeHeadless` con un array de argumentos
(sin shell intermedia), pasa la ruta **tal cual**. Consecuencias:

- Una ruta con un `$` literal (p.ej. `/tmp/ghidra $test`) funciona sin escapes.
- Una ruta que empiece por `$GHIDRA_HOME` o `$USER_HOME` la expande Ghidra solo.
- No hace falta escapar nada manualmente.

## Version minima de JDK

Se puede leer en `<GHIDRA>/Ghidra/application.properties`:

```properties
application.java.min=25
application.java.max=
application.java.compiler=25
```

Ghidra 12.x exige JDK 21 o superior (12.2, JDK 25). Comprueba con:

```bash
java -version
```

## Diferencias de API entre Ghidra 11 y 12 (post-script)

El post-script `DumpFunctions.java` esta escrito para **Ghidra 12.x**. Si se
compila contra Ghidra 11, cambia lo siguiente:

| Ghidra 12.x | Ghidra 11.x | Nota |
| --- | --- | --- |
| `ghidra.program.model.listing.FunctionSignature` | `ghidra.program.model.listing.Signature` | Interfaz renombrada |
| `FunctionSignature.getArguments()` -> `ParameterDefinition[]` | `Signature.getParameters()` -> `Parameter[]` | Cambia la forma de leer los parametros |
| `Function.getParentNamespace()` | `Function.getNamespace()` | `Function` ahora **extiende** `Namespace` |
| `HighFunction.getSignature()` | no existe en 12.x | La firma refinada se relee del propio `Function` tras decompilar |

Otros detalles de la API del decompilador usada por el post-script:

```java
DecompInterface decomp = new DecompInterface();
DecompileOptions options = new DecompileOptions();
options.setEliminateUnreachable(true);
decomp.setOptions(options);
decomp.toggleCCode(true);
decomp.toggleSyntaxTree(true);
decomp.setSimplificationStyle("decompile");
decomp.openProgram(program);

DecompileResults res = decomp.decompileFunction(func, timeoutSeconds, monitor);
String c = res.getDecompiledFunction().getC();
```

En modo headless **no** se puede usar
`DecompilerUtils.getDecompileOptions(state.getTool(), program)` porque no hay
`Tool`; hay que construir `new DecompileOptions()` directamente.

## Notas de Java

- Los scripts `.java` de Ghidra se compilan al vuelo (`JavaScriptProvider`), no
  hace falta compilarlos por separado. El nombre del fichero **debe** coincidir con
  la clase publica.
- El post-script recibe sus argumentos en `getScriptArgs()`. Con
  `-postScript DumpFunctions.java <outdir> <timeout>` se obtienen `["<outdir>", "<timeout>"]`.
- Los scripts Java se ejecutan con el classpath del bundle de Ghidra, asi que las
  APIs de `ghidra.app.decompiler`, `ghidra.program.model.*` y `ghidra.util.*`
  estan disponibles sin dependencias externas.
