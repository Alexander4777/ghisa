#!/usr/bin/env bash
#
# dump_functions.sh
#
# Analiza un binario con Ghidra en modo headless y vuelca todas sus funciones
# junto con el pseudocodigo C decompilado por Ghidra.
#
# Uso basico:
#   dump_functions.sh --analyze-headless /opt/ghidra/support/analyzeHeadless \
#                     --binary /ruta/al/binario
#
# Ver --help para todas las opciones.

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"

# --------------------------------------------------------------------------
# valores por defecto
# --------------------------------------------------------------------------
ANALYZE_HEADLESS=""
BINARY=""
OUTPUT_DIR="./ghidra-dump"
PROJECT_NAME="ghidra_dump"
PROJECT_DIR=""
DECOMPILE_TIMEOUT=60
ANALYSIS_TIMEOUT=600
MAX_MEMORY=""
LANGUAGE=""
CSPEC=""
LOADER=""
KEEP_PROJECT=0
DRY_RUN=0
NO_PERSIST=0
VERBOSE=0

GHIDRA_SCRIPT="DumpFunctions.java"

# --------------------------------------------------------------------------
# helpers
# --------------------------------------------------------------------------
RED=$'\033[0;31m'; GREEN=$'\033[0;32m'; YELLOW=$'\033[1;33m'; BLUE=$'\033[0;34m'; RESET=$'\033[0m'
if [ ! -t 1 ]; then RED=""; GREEN=""; YELLOW=""; BLUE=""; RESET=""; fi

info()  { printf '%s[i]%s %s\n' "$BLUE" "$RESET" "$*"; }
ok()    { printf '%s[+]%s %s\n' "$GREEN" "$RESET" "$*"; }
warn()  { printf '%s[!]%s %s\n' "$YELLOW" "$RESET" "$*" >&2; }
err()   { printf '%s[x]%s %s\n' "$RED" "$RESET" "$*" >&2; }
die()   { err "$*"; exit 1; }

usage() {
	cat <<'EOF'
dump_functions.sh - vuelca funciones y pseudocodigo de un binario usando Ghidra headless

REQUERIDOS:
  --analyze-headless <ruta>   Ruta al script 'analyzeHeadless' de Ghidra
                               (o a un directorio support/ que lo contenga).
  --binary <ruta>              Binario a analizar.

OPCIONES:
  --output <dir>               Directorio de salida (default: ./ghidra-dump)
  --project-name <nombre>      Nombre del proyecto Ghidra (default: ghidra_dump)
  --project-dir <dir>          Directorio del proyecto Ghidra
                               (default: temporal, se elimina al terminar)
  --timeout <seg>              Timeout de decompilacion por funcion (default: 60)
  --analysis-timeout <seg>     Timeout de analisis por fichero (default: 600)
  --max-memory <tamaño>        Memoria maxima de la JVM, p.ej. 4G
  --language <langID>          Forzar lenguaje, p.ej. x86:LE:64:default
  --cspec <cspecID>            Forzar compiler spec, p.ej. windows
  --loader <nombre>            Forzar loader, p.ej. PELoader
  --keep-project               No borrar el proyecto Ghidra temporal
  --no-persist                 No guardar el proyecto tras el analisis
  --verbose                    Salida detallada de Ghidra
  --dry-run                    Muestra el comando sin ejecutarlo
  -h, --help                   Esta ayuda

SALIDAS (en <output>):
  functions.md      Informe con el pseudocodigo de cada funcion
  functions.json    Metadatos estructurados (JSON)
  pseudocode/*.c    Un fichero por funcion con su pseudocodigo
  summary.txt       Listado resumido de funciones
EOF
}

# --------------------------------------------------------------------------
# parsing de argumentos
# --------------------------------------------------------------------------
while [ $# -gt 0 ]; do
	case "$1" in
		--analyze-headless) ANALYZE_HEADLESS="${2:-}"; shift 2 ;;
		--analyze-headless=*) ANALYZE_HEADLESS="${1#*=}"; shift ;;
		--binary|-b) BINARY="${2:-}"; shift 2 ;;
		--binary=*) BINARY="${1#*=}"; shift ;;
		--output|-o) OUTPUT_DIR="${2:-}"; shift 2 ;;
		--output=*) OUTPUT_DIR="${1#*=}"; shift ;;
		--project-name) PROJECT_NAME="${2:-}"; shift 2 ;;
		--project-name=*) PROJECT_NAME="${1#*=}"; shift ;;
		--project-dir) PROJECT_DIR="${2:-}"; shift 2 ;;
		--project-dir=*) PROJECT_DIR="${1#*=}"; shift ;;
		--timeout|-t) DECOMPILE_TIMEOUT="${2:-}"; shift 2 ;;
		--timeout=*) DECOMPILE_TIMEOUT="${1#*=}"; shift ;;
		--analysis-timeout) ANALYSIS_TIMEOUT="${2:-}"; shift 2 ;;
		--analysis-timeout=*) ANALYSIS_TIMEOUT="${1#*=}"; shift ;;
		--max-memory) MAX_MEMORY="${2:-}"; shift 2 ;;
		--max-memory=*) MAX_MEMORY="${1#*=}"; shift ;;
		--language) LANGUAGE="${2:-}"; shift 2 ;;
		--language=*) LANGUAGE="${1#*=}"; shift ;;
		--cspec) CSPEC="${2:-}"; shift 2 ;;
		--cspec=*) CSPEC="${1#*=}"; shift ;;
		--loader) LOADER="${2:-}"; shift 2 ;;
		--loader=*) LOADER="${1#*=}"; shift ;;
		--keep-project) KEEP_PROJECT=1; shift ;;
		--no-persist) NO_PERSIST=1; shift ;;
		--verbose|-v) VERBOSE=1; shift ;;
		--dry-run) DRY_RUN=1; shift ;;
		-h|--help) usage; exit 0 ;;
		*) die "Opcion desconocida: $1 (usa --help)" ;;
	esac
done

# --------------------------------------------------------------------------
# validaciones
# --------------------------------------------------------------------------
if [ -z "$ANALYZE_HEADLESS" ] && [ -z "$BINARY" ]; then
	usage
	die "Faltan --analyze-headless y/o --binary"
fi

# --- localizar analyzeHeadless -------------------------------------------
resolve_analyze_headless() {
	local candidate
	if [ -n "$ANALYZE_HEADLESS" ]; then
		if [ -x "$ANALYZE_HEADLESS" ]; then
			printf '%s\n' "$ANALYZE_HEADLESS"; return 0
		fi
		if [ -f "$ANALYZE_HEADLESS" ] && [ ! -x "$ANALYZE_HEADLESS" ]; then
			chmod +x "$ANALYZE_HEADLESS" 2>/dev/null || true
			if [ -x "$ANALYZE_HEADLESS" ]; then
				printf '%s\n' "$ANALYZE_HEADLESS"; return 0
			fi
		fi
		# ¿es un directorio support/?
		if [ -d "$ANALYZE_HEADLESS" ]; then
			for candidate in "$ANALYZE_HEADLESS/analyzeHeadless" "$ANALYZE_HEADLESS/../support/analyzeHeadless"; do
				if [ -x "$candidate" ]; then printf '%s\n' "$(cd "$(dirname "$candidate")" && pwd)/$(basename "$candidate")"; return 0; fi
			done
		fi
		return 1
	fi

	# busqueda automatica como fallback
	local roots=()
	[ -n "${GHIDRA_HOME:-}" ] && roots+=("$GHIDRA_HOME/support")
	roots+=(/opt/ghidra*/support /usr/share/ghidra*/support "$HOME"/ghidra*/support
	        /usr/local/ghidra*/support /opt/ghidra*/Ghidra/support)
	for candidate in "${roots[@]}"; do
		[ -x "$candidate/analyzeHeadless" ] || continue
		printf '%s\n' "$(cd "$candidate" && pwd)/analyzeHeadless"; return 0
	done
	if command -v analyzeHeadless >/dev/null 2>&1; then
		command -v analyzeHeadless; return 0
	fi
	return 1
}

if ! AH="$(resolve_analyze_headless)"; then
	die "No se encuentra 'analyzeHeadless'. Indica su ubicacion con --analyze-headless <ruta>."
fi

if [ ! -f "$BINARY" ]; then
	die "El binario no existe: $BINARY"
fi
BINARY="$(cd "$(dirname "$BINARY")" && pwd)/$(basename "$BINARY")"

if ! [[ "$DECOMPILE_TIMEOUT" =~ ^[0-9]+$ ]]; then
	die "--timeout debe ser un numero entero (segundos)"
fi
if ! [[ "$ANALYSIS_TIMEOUT" =~ ^[0-9]+$ ]]; then
	die "--analysis-timeout debe ser un numero entero (segundos)"
fi

# --- preparar directorios -------------------------------------------------
OUTPUT_DIR="$(mkdir -p "$OUTPUT_DIR" && cd "$OUTPUT_DIR" && pwd -P)"
PSEUDO_DIR="$OUTPUT_DIR/pseudocode"
mkdir -p "$PSEUDO_DIR"

TMP_PROJECT_DIR=""
cleanup() {
	local rc=$?
	if [ -n "$TMP_PROJECT_DIR" ] && [ "$KEEP_PROJECT" -eq 0 ] && [ -d "$TMP_PROJECT_DIR" ]; then
		rm -rf "$TMP_PROJECT_DIR"
	fi
	return $rc
}
trap cleanup EXIT

if [ -n "$PROJECT_DIR" ]; then
	mkdir -p "$PROJECT_DIR"
	PROJECT_DIR="$(cd "$PROJECT_DIR" && pwd -P)"
else
	TMP_PROJECT_DIR="$(mktemp -d -t ghidra-dump-XXXXXX)"
	PROJECT_DIR="$TMP_PROJECT_DIR"
fi

# --- construir el comando analyzeHeadless ---------------------------------
# segun el README de analyzeHeadless:
#   analyzeHeadless <project_location> <project_name> [import] [postScript] [scriptPath] ...
#
# Nota sobre -scriptPath: el README dice que "$GHIDRA_HOME" / "$USER_HOME" deben
# ir escapados con '\' en Unix, pero ese '\' lo consume la shell. Como aqui
# pasamos el path como argumento (sin shell), se envia tal cual: Ghidra expande
# solo los prefijos "$GHIDRA_HOME" y "$USER_HOME" (generic.util.Path.fromPathString)
# y trata el resto de la ruta de forma literal.
SCRIPT_PATH="$SCRIPT_DIR"

LOG_FILE="$OUTPUT_DIR/ghidra-analyze.log"

CMD=(
	"$AH"
	"$PROJECT_DIR"
	"$PROJECT_NAME"
	-import "$BINARY"
	-postScript "$GHIDRA_SCRIPT" "$OUTPUT_DIR" "$DECOMPILE_TIMEOUT"
	-scriptPath "$SCRIPT_PATH"
	-analysisTimeoutPerFile "$ANALYSIS_TIMEOUT"
	-overwrite
	-log "$LOG_FILE"
)

[ -n "$MAX_MEMORY" ] && export GHIDRA_HEADLESS_MAXMEM="$MAX_MEMORY"
[ "$NO_PERSIST" -eq 1 ] && CMD+=( -readOnly )
[ -n "$LANGUAGE" ] && CMD+=( -processor "$LANGUAGE" )
[ -n "$CSPEC" ] && CMD+=( -cspec "$CSPEC" )
[ -n "$LOADER" ] && CMD+=( -loader "$LOADER" )
[ "$VERBOSE" -eq 1 ] && CMD+=( -scriptlog "$OUTPUT_DIR/ghidra-script.log" )

if [ "$DRY_RUN" -eq 1 ]; then
	printf '%s' "${YELLOW}Comando:${RESET} "
	printf '%q ' "${CMD[@]}"
	printf '\n'
	exit 0
fi

info "Binario      : $BINARY"
info "Proyecto     : $PROJECT_DIR/$PROJECT_NAME"
info "Salida       : $OUTPUT_DIR"
info "Timeout dec. : ${DECOMPILE_TIMEOUT}s"
info "Ghidra log   : $LOG_FILE"
echo

# --- ejecutar --------------------------------------------------------------
set +e
"${CMD[@]}"
RC=$?
set -e

if [ $RC -ne 0 ]; then
	err "analyzeHeadless termino con codigo $RC"
	[ -f "$LOG_FILE" ] && err "revisa $LOG_FILE"
	exit $RC
fi

# --- validacion de salidas ------------------------------------------------
JSON="$OUTPUT_DIR/functions.json"
MD="$OUTPUT_DIR/functions.md"

if [ ! -f "$JSON" ]; then
	warn "No se genero functions.json; revisa $LOG_FILE"
	exit 1
fi

FUNC_COUNT="$(grep -o '"function_count": [0-9]*' "$JSON" | grep -o '[0-9]*' | head -1)"
FUNC_COUNT="${FUNC_COUNT:-0}"
DEC_COUNT="$(grep -c '"decompiled": true' "$JSON" || true)"
PSEUDO_COUNT="$(find "$PSEUDO_DIR" -name '*.c' -type f 2>/dev/null | wc -l | tr -d ' ')"

echo
ok "Analisis completado"
printf '    Funciones detectadas : %s\n' "$FUNC_COUNT"
printf '    Funciones decompiladas: %s\n' "$DEC_COUNT"
printf '    Ficheros pseudocodigo : %s (%s)\n' "$PSEUDO_COUNT" "$PSEUDO_DIR"
printf '    Informe              : %s\n' "$MD"
printf '    JSON                 : %s\n' "$JSON"
