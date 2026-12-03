---
name: Ghidra Dump Functions
description: Analiza un binario con Ghidra headless, vuelca todas sus funciones y genera el pseudocodigo decompilado de cada una. Usar cuando el usuario pida desensamblar, descompilar, extraer funciones, listar simbolos o obtener pseudocodigo de un binario (ELF, PE, Mach-O, firmware, .so, .exe).
---

# Ghidra Dump Functions

Analiza un binario con Ghidra en modo headless, extrae todas sus funciones y genera
el pseudocodigo decompilado de cada una, interpretando el resultado.

El flujo se apoya en un script shell (`scripts/dump_functions.sh`) que orquesta
`analyzeHeadless` y un post-script de Ghidra (`scripts/DumpFunctions.java`) que vuelca
funciones y pseudocodigo.

## Workflow

### 1. Preguntar los datos al usuario

**NUNCA asumas la ubicacion de `analyzeHeadless`. Preguntala siempre** con la
herramienta `question`, junto con el resto de datos necesarios. Pide en una sola
llamada (o como maximo dos) para no molestar:

1. **Ubicacion de `analyzeHeadless`** — obligatorio. Ruta al script dentro de
   `<GHIDRA>/support/`, por ejemplo `/opt/ghidra_12.2_PUBLIC/support/analyzeHeadless`.
   Acepta tambien el directorio `support/` o la raiz de Ghidra.
2. **Ruta del binario** — obligatorio. Ruta absoluta al fichero a analizar.
3. **Directorio de salida** — opcional (por defecto `./ghidra-dump`).
4. **Opciones adicionales** — opcional: timeout de decompilacion, memoria maxima,
   lenguaje/compilador forzado, loader, etc.

Ejemplo de llamada:

```json
{
  "questions": [
    {
      "header": "analyzeHeadless",
      "question": "¿Donde esta el script analyzeHeadless de tu instalacion de Ghidra?",
      "options": [
        { "label": "/opt/ghidra_12.2_PUBLIC/support/analyzeHeadless", "description": "Ruta absoluta al script" },
        { "label": "Usar $GHIDRA_HOME", "description": "Resolver via la variable de entorno GHIDRA_HOME" }
      ]
    },
    {
      "header": "Binario",
      "question": "¿Que binario quieres analizar?",
      "options": [{ "label": "Ruta absoluta", "description": "Indica la ruta completa del fichero" }]
    }
  ]
}
```

Si el usuario responde con una ruta a un directorio, el script ya la normaliza
(acepta la raiz de Ghidra o el directorio `support/`).

### 2. Comprobar prerrequisitos

Antes de ejecutar, verifica:

- **Java**: Ghidra exige una version minima de JDK. Consultala en
  `<GHIDRA>/Ghidra/application.properties` (clave `application.java.min`) y comparala
  con `java -version`. Si no cumple, avisa al usuario antes de lanzar.
- **Espacio en disco** y permisos de escritura en el directorio de salida.
- El binario existe y es legible.

### 3. Ejecutar el dump

Desde el directorio de la skill, lanza el script shell:

```bash
scripts/dump_functions.sh \
  --analyze-headless /ruta/a/analyzeHeadless \
  --binary /ruta/al/binario \
  --output ./ghidra-dump
```

Opciones disponibles (`--help` las lista todas):

| Opcion | Descripcion |
| --- | --- |
| `--analyze-headless <ruta>` | Ruta a `analyzeHeadless` (o directorio `support/`) |
| `--binary <ruta>` | Binario a analizar |
| `--output <dir>` | Directorio de salida (def. `./ghidra-dump`) |
| `--timeout <seg>` | Timeout de decompilacion por funcion (def. 60) |
| `--analysis-timeout <seg>` | Timeout de analisis por fichero (def. 600) |
| `--max-memory <tam>` | Memoria de la JVM, p.ej. `4G` |
| `--language <id>` / `--cspec <id>` | Forzar lenguaje o compilador |
| `--loader <nombre>` | Forzar loader (PE, ELF, ...) |
| `--keep-project` | Conservar el proyecto Ghidra temporal |
| `--dry-run` | Mostrar el comando sin ejecutarlo |

Si no se pasa `--analyze-headless`, el script intenta localizarlo solo
(`$GHIDRA_HOME/support`, `/opt/ghidra*/support`, `~/ghidra*/support`, `PATH`),
pero **lo correcto es usar la ruta que confirmo el usuario**.

El script usa un proyecto Ghidra temporal que borra al terminar y devuelve codigo
de salida 0 solo si se genero el informe.

### 4. Interpretar el resultado

Salidas en el directorio de salida:

| Fichero | Contenido |
| --- | --- |
| `functions.md` | Informe Markdown: indice + pseudocodigo de cada funcion |
| `functions.json` | Metadatos estructurados (firma, tamaño, callers, callees, error) |
| `pseudocode/<nombre>_<addr>.c` | Un fichero por funcion con su pseudocodigo |
| `summary.txt` | Listado resumido (direccion, nombre, tamaño, estado) |
| `ghidra-analyze.log` | Log de Ghidra (util si algo falla) |

Ahora viene la parte importante: **interpreta el pseudocodigo**, no solo lo copies.

Para cada funcion (empieza por las de mayor tamano y las que aparecen en el
indice como punto de entrada) redacta una ficha con:

- **Proposito**: que hace la funcion segun el pseudocodigo.
- **Firma y parametros**: que recibe y que devuelve, con el tipo inferido.
- **Logica**: algoritmo resumido (bucles, ramas, validaciones, recursos que libera).
- **Comportamiento notable**: condiciones de error, valores magic, cadenas de
  comparacion, llamadas a funciones internas o a la libc, uso de punteros/sensores.
- **Llamadas**: a que funciones llama y que funciones la llaman.

Reglas para la interpretacion:

- Basa **siempre** en el pseudocodigo generado; no inventes comportamiento.
- Si el pseudocodigo es trivial (un thunk, un stub, una funcion externa), dilo
  explicitamente en lugar de forzar una explicacion.
- Usa los nombres de `functions.json` (`callers`/`callees`) para encajar el rol de
  cada funcion dentro del binario.
- Si una funcion no se decompilo, indica el `error` que reporta el JSON.

Presenta el resultado al usuario en Markdown: primero un resumen del binario
(formato, lenguaje, numero de funciones) y despues las fichas por funcion,
incluyendo el pseudocodigo en bloques ```c.

### 5. Casos especiales

- **Binario grande**: el analisis y la decompilacion tardan. Avisa al usuario antes
  de lanzar y considera subir `--timeout` o bajar `--analysis-timeout`.
- **Binario sin simbolos**: Ghidra genera nombres `FUN_XXXXXXXX`; interpretalo
  igualmente a partir del pseudocodigo.
- **Firmware / imagenes**: usa `--loader` o `--language`/`--cspec` si Ghidra no
  detecta el formato automaticamente.
- **Volver a analizar el mismo binario**: el script usa `-overwrite`, se puede
  relanzar sin problema.

## Troubleshooting

| Sintoma | Causa probable | Solucion |
| --- | --- | --- |
| `No se encuentra 'analyzeHeadless'` | Ruta incorrecta | Pregunta de nuevo la ubicacion y pasala con `--analyze-headless` |
| `Script not found: DumpFunctions.java` | El directorio de scripts no se encontro | No muevas `scripts/` fuera de la skill; el script lo pasa en `-scriptPath` |
| `UnsupportedClassVersionError` | JDK demasiado antiguo | Actualiza el JDK segun `application.java.min` de `application.properties` |
| `OutOfMemoryError` | Memoria insuficiente | Sube `--max-memory 4G` |
| `No se genero functions.json` | Fallo en el post-script | Revisa `ghidra-analyze.log` en el directorio de salida |
| Pocas funciones decompiladas | Formato no reconocido o sin autoanalysis | Fuerza `--loader` / `--language` / `--cspec`, o usa `--keep-project` y abre el proyecto en la GUI |

Detalles adicionales del `analyzeHeadless` y diferencias de API entre versiones de
Ghidra: `references/analyzeHeadless.md`.
