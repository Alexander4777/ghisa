/* Ghidra headless post-script: dump every function of the analyzed program
 * together with its decompiled C pseudocode.
 *
 * Usage (via analyzeHeadless):
 *   analyzeHeadless <project_dir> <project_name> -import <binary> \
 *       -postScript DumpFunctions.java <output_dir> [timeout_secs]
 *
 * Script args (getScriptArgs()):
 *   args[0] output directory (default: current directory)
 *   args[1] decompiler timeout in seconds (default: 60)
 *
 * Outputs written into <output_dir>:
 *   functions.json          machine readable metadata for every function
 *   functions.md            human readable report with the pseudocode inline
 *   pseudocode/<name>.c     one file per function with its pseudocode
 */
//@category Analysis

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import ghidra.app.decompiler.DecompInterface;
import ghidra.app.decompiler.DecompileOptions;
import ghidra.app.decompiler.DecompileResults;
import ghidra.app.script.GhidraScript;
import ghidra.program.model.address.Address;
import ghidra.program.model.data.ParameterDefinition;
import ghidra.program.model.listing.Function;
import ghidra.program.model.listing.FunctionIterator;
import ghidra.program.model.listing.FunctionSignature;
import ghidra.program.model.symbol.Namespace;
import ghidra.util.task.TaskMonitor;

public class DumpFunctions extends GhidraScript {

	private static final String DEFAULT_OUT = "ghidra-dump";
	private static final int DEFAULT_TIMEOUT = 60;

	private static final String[] PSEUDO_DIR = { "pseudocode" };

	@Override
	public void run() throws Exception {
		String[] args = getScriptArgs();
		String outDirName = (args.length > 0 && !args[0].isEmpty()) ? args[0] : DEFAULT_OUT;
		int timeout = DEFAULT_TIMEOUT;
		if (args.length > 1 && !args[1].isEmpty()) {
			try {
				timeout = Integer.parseInt(args[1].trim());
			}
			catch (NumberFormatException e) {
				println("[!] Invalid timeout '" + args[1] + "', using " + DEFAULT_TIMEOUT + "s");
				timeout = DEFAULT_TIMEOUT;
			}
		}

		Path outDir = Paths.get(outDirName).toAbsolutePath().normalize();
		Path pseudoDir = outDir.resolve(PSEUDO_DIR[0]);
		Files.createDirectories(pseudoDir);

		println("[+] Program : " + currentProgram.getName());
		println("[+] Language: " + currentProgram.getLanguageID() + " / " +
			currentProgram.getCompilerSpec().getCompilerSpecID());
		println("[+] Output  : " + outDir);

		DecompInterface decomp = new DecompInterface();
		DecompileOptions options = new DecompileOptions();
		options.setEliminateUnreachable(true);
		decomp.setOptions(options);
		decomp.toggleCCode(true);
		decomp.toggleSyntaxTree(true);
		decomp.setSimplificationStyle("decompile");

		boolean opened = false;
		try {
			opened = decomp.openProgram(currentProgram);
			if (!opened) {
				println("[!] Decompiler could not open the program: " + decomp.getLastMessage());
			}

			List<FuncInfo> infos = new ArrayList<>();
			FunctionIterator it = currentProgram.getFunctionManager().getFunctions(true);
			while (it.hasNext() && !monitor.isCancelled()) {
				Function f = it.next();
				FuncInfo info = analyze(f, decomp, opened, timeout, pseudoDir, monitor);
				infos.add(info);
				if (infos.size() % 25 == 0) {
					println("[+] ... processed " + infos.size() + " functions");
				}
			}

			// resolve callers now that every callee list has been collected
			resolveCallers(infos);

			writeJson(outDir.resolve("functions.json"), infos);
			writeMarkdown(outDir.resolve("functions.md"), infos);
			writeSummary(outDir.resolve("summary.txt"), infos);

			int ok = 0;
			int failed = 0;
			for (FuncInfo i : infos) {
				if (i.error == null) {
					ok++;
				}
				else {
					failed++;
				}
			}
			println("[+] Done. functions=" + infos.size() + " decompiled=" + ok + " failed=" + failed);
			println("[+] Report: " + outDir.resolve("functions.md"));
		}
		finally {
			if (opened) {
				decomp.dispose();
			}
		}
	}

	/* ------------------------------------------------------------------ */

	private FuncInfo analyze(Function f, DecompInterface decomp, boolean opened, int timeout,
			Path pseudoDir, TaskMonitor monitor) throws IOException {

		FuncInfo info = new FuncInfo();
		info.name = f.getName();
		Namespace parent = f.getParentNamespace();
		info.namespace = (parent == null) ? "" : parent.getName(true);
		info.entry = "0x" + f.getEntryPoint().toString();
		info.entryRaw = f.getEntryPoint().toString();
		info.size = f.getBody() == null ? 0 : f.getBody().getNumAddresses();
		info.isThunk = f.isThunk();
		info.isExternal = f.isExternal();
		info.comment = f.getComment();

		captureSignature(f, info);

		Set<String> callees = new LinkedHashSet<>();
		for (Function c : f.getCalledFunctions(monitor)) {
			callees.add(c.getName());
		}
		info.callees.addAll(callees);

		// decompile
		String cCode = null;
		String error = null;
		if (opened && !f.isExternal()) {
			try {
				DecompileResults res = decomp.decompileFunction(f, timeout, monitor);
				if (res != null && res.decompileCompleted()) {
					if (res.getDecompiledFunction() != null) {
						cCode = res.getDecompiledFunction().getC();
					}
					// el decompilador refina la firma en la base de datos:
					// releemosla para obtener el prototipo final
					captureSignature(f, info);
				}
				else if (res != null) {
					error = res.getErrorMessage() == null ? "decompilation did not complete"
							: res.getErrorMessage();
				}
				else {
					error = "no decompile results";
				}
			}
			catch (Exception e) {
				error = e.getClass().getSimpleName() + ": " + e.getMessage();
			}
		}
		else if (f.isExternal()) {
			error = "external function (not decompiled)";
		}
		else {
			error = "decompiler unavailable";
		}

		if (cCode == null && error == null) {
			error = "empty decompilation result";
		}

		info.error = error;
		info.decompiled = (cCode != null);

		if (cCode != null) {
			String baseName = uniqueFileName(info);
			Path pseudoFile = pseudoDir.resolve(baseName + ".c");
			info.pseudocodeFile = PSEUDO_DIR[0] + "/" + baseName + ".c";
			info.pseudocodePath = pseudoFile.toString();
			writePseudocode(pseudoFile, f, info, cCode);
		}

		return info;
	}

	private void captureSignature(Function f, FuncInfo info) {
		FunctionSignature sig = f.getSignature();
		if (sig == null) {
			return;
		}
		info.signature = sig.getPrototypeString();
		info.returnType = sig.getReturnType() == null ? "void"
				: sig.getReturnType().getDisplayName();
		info.params.clear();
		for (ParameterDefinition p : sig.getArguments()) {
			info.params.add(p.getName() + " " +
				(p.getDataType() == null ? "undefined" : p.getDataType().getDisplayName()));
		}
	}

	private String uniqueFileName(FuncInfo info) {
		String raw = info.namespace.isEmpty() ? info.name : info.namespace + "_" + info.name;
		StringBuilder sb = new StringBuilder();
		for (char ch : raw.toCharArray()) {
			if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') ||
				ch == '-' || ch == '_') {
				sb.append(ch);
			}
			else {
				sb.append('_');
			}
		}
		String base = sb.toString();
		if (base.isEmpty()) {
			base = "func";
		}
		if (base.length() > 100) {
			base = base.substring(0, 100);
		}
		return base + "_" + info.entryRaw;
	}

	private void writePseudocode(Path file, Function f, FuncInfo info, String cCode) throws IOException {
		try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
			w.println("/*");
			w.println(" * Function  : " + info.name);
			if (!info.namespace.isEmpty()) {
				w.println(" * Namespace : " + info.namespace);
			}
			w.println(" * Address   : " + info.entry);
			w.println(" * Size      : " + info.size + " bytes");
			if (info.signature != null) {
				w.println(" * Signature : " + info.signature);
			}
			if (info.comment != null && !info.comment.isEmpty()) {
				w.println(" * Comment   : " + info.comment.replace("\n", " "));
			}
			w.println(" * Calls     : " + String.join(", ", info.callees));
			w.println(" */");
			w.println();
			w.println(cCode);
		}
	}

	/* ------------------------------------------------------------------ */

	private void resolveCallers(List<FuncInfo> infos) {
		java.util.Map<String, Set<String>> callers = new java.util.HashMap<>();
		for (FuncInfo i : infos) {
			for (String callee : i.callees) {
				callers.computeIfAbsent(callee, k -> new LinkedHashSet<>()).add(i.name);
			}
		}
		for (FuncInfo i : infos) {
			Set<String> c = callers.get(i.name);
			if (c != null) {
				i.callers.addAll(c);
			}
		}
	}

	private void writeJson(Path file, List<FuncInfo> infos) throws IOException {
		try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
			w.println("{");
			w.println("  \"program\": " + jsonString(currentProgram.getName()) + ",");
			w.println("  \"language\": " + jsonString(currentProgram.getLanguageID().toString()) + ",");
			w.println("  \"compiler_spec\": " +
				jsonString(currentProgram.getCompilerSpec().getCompilerSpecID().toString()) + ",");
			w.println("  \"executable_format\": " +
				jsonString(String.valueOf(currentProgram.getExecutableFormat())) + ",");
			w.println("  \"function_count\": " + infos.size() + ",");
			w.println("  \"functions\": [");
			for (int i = 0; i < infos.size(); i++) {
				FuncInfo f = infos.get(i);
				w.println("    {");
				w.println("      \"name\": " + jsonString(f.name) + ",");
				w.println("      \"namespace\": " + jsonString(f.namespace) + ",");
				w.println("      \"entry\": " + jsonString(f.entry) + ",");
				w.println("      \"size\": " + f.size + ",");
				w.println("      \"signature\": " + jsonString(f.signature) + ",");
				w.println("      \"return_type\": " + jsonString(f.returnType) + ",");
				w.println("      \"params\": " + jsonArray(f.params) + ",");
				w.println("      \"is_thunk\": " + f.isThunk + ",");
				w.println("      \"is_external\": " + f.isExternal + ",");
				w.println("      \"comment\": " + jsonString(f.comment) + ",");
				w.println("      \"callers\": " + jsonArray(f.callers) + ",");
				w.println("      \"callees\": " + jsonArray(f.callees) + ",");
				w.println("      \"decompiled\": " + f.decompiled + ",");
				w.println("      \"pseudocode_file\": " + jsonString(f.pseudocodeFile) + ",");
				w.println("      \"error\": " + jsonString(f.error));
				w.println("    }" + (i < infos.size() - 1 ? "," : ""));
			}
			w.println("  ]");
			w.println("}");
		}
	}

	private void writeMarkdown(Path file, List<FuncInfo> infos) throws IOException {
		try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
			w.println("# Function dump - " + currentProgram.getName());
			w.println();
			w.println("- **Language**: `" + currentProgram.getLanguageID() + "`");
			w.println("- **Compiler spec**: `" + currentProgram.getCompilerSpec().getCompilerSpecID() + "`");
			w.println("- **Format**: `" + currentProgram.getExecutableFormat() + "`");
			w.println("- **Functions**: " + infos.size());
			w.println();

			w.println("## Index");
			w.println();
			for (FuncInfo f : infos) {
				w.println("- [`" + f.name + "`](#" + anchor(f) + ") - " + f.entry +
					" (" + f.size + " bytes)" +
					(f.decompiled ? "" : " - _not decompiled_"));
			}
			w.println();

			for (FuncInfo f : infos) {
				w.println("<a id=\"" + anchor(f) + "\"></a>");
				w.println();
				w.println("## " + f.name);
				w.println();
				w.println("| Field | Value |");
				w.println("| --- | --- |");
				w.println("| Address | `" + f.entry + "` |");
				if (!f.namespace.isEmpty()) {
					w.println("| Namespace | `" + f.namespace + "` |");
				}
				w.println("| Size | " + f.size + " bytes |");
				if (f.signature != null) {
					w.println("| Signature | `" + f.signature + "` |");
				}
				if (f.comment != null && !f.comment.isEmpty()) {
					w.println("| Comment | " + f.comment.replace("\n", " ") + " |");
				}
				if (!f.callers.isEmpty()) {
					w.println("| Called by | " + String.join(", ", f.callers) + " |");
				}
				if (!f.callees.isEmpty()) {
					w.println("| Calls | " + String.join(", ", f.callees) + " |");
				}
				w.println();

				if (f.decompiled) {
					w.println("### Pseudocode");
					w.println();
					w.println("```c");
					w.println(readPseudocode(f));
					w.println("```");
					w.println();
				}
				else {
					w.println("_Not decompiled: " + (f.error == null ? "unknown" : f.error) + "_");
					w.println();
				}
			}
		}
	}

	private String readPseudocode(FuncInfo f) {
		try {
			if (f.pseudocodePath == null) {
				return "";
			}
			Path p = Paths.get(f.pseudocodePath);
			if (!Files.exists(p)) {
				return "";
			}
			String content = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
			// strip the metadata header comment block
			int idx = content.indexOf("*/");
			if (content.startsWith("/*") && idx >= 0) {
				content = content.substring(idx + 2);
			}
			return content.trim();
		}
		catch (IOException e) {
			return "";
		}
	}

	private void writeSummary(Path file, List<FuncInfo> infos) throws IOException {
		try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8))) {
			w.println("Program : " + currentProgram.getName());
			w.println("Language: " + currentProgram.getLanguageID() + " / " +
				currentProgram.getCompilerSpec().getCompilerSpecID());
			w.println("Functions: " + infos.size());
			w.println();
			for (FuncInfo f : infos) {
				w.println(f.entry + "  " + f.name + "  (" + f.size + " bytes)" +
					(f.decompiled ? "" : "  [not decompiled: " + f.error + "]"));
			}
		}
	}

	/* ------------------------------------------------------------------ */

	private static String anchor(FuncInfo info) {
		StringBuilder sb = new StringBuilder();
		for (char ch : info.name.toCharArray()) {
			if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '_') {
				sb.append(Character.toLowerCase(ch));
			}
			else {
				sb.append('-');
			}
		}
		sb.append('-').append(info.entryRaw.toLowerCase());
		return sb.toString();
	}

	private static String jsonString(String s) {
		if (s == null) {
			return "null";
		}
		StringBuilder sb = new StringBuilder("\"");
		for (char ch : s.toCharArray()) {
			switch (ch) {
				case '"':
					sb.append("\\\"");
					break;
				case '\\':
					sb.append("\\\\");
					break;
				case '\n':
					sb.append("\\n");
					break;
				case '\r':
					sb.append("\\r");
					break;
				case '\t':
					sb.append("\\t");
					break;
				case '\b':
					sb.append("\\b");
					break;
				case '\f':
					sb.append("\\f");
					break;
				default:
					if (ch < 0x20) {
						sb.append(String.format("\\u%04x", (int) ch));
					}
					else {
						sb.append(ch);
					}
			}
		}
		return sb.append("\"").toString();
	}

	private static String jsonArray(List<String> items) {
		if (items.isEmpty()) {
			return "[]";
		}
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < items.size(); i++) {
			sb.append(jsonString(items.get(i)));
			if (i < items.size() - 1) {
				sb.append(", ");
			}
		}
		return sb.append("]").toString();
	}

	/* ------------------------------------------------------------------ */

	private static class FuncInfo {
		String name;
		String namespace = "";
		String entry = "";
		String entryRaw = "";
		long size;
		String signature;
		String declaredSignature;
		String returnType;
		String comment;
		boolean isThunk;
		boolean isExternal;
		boolean decompiled;
		String pseudocodeFile;
		String pseudocodePath;
		String error;
		List<String> params = new ArrayList<>();
		List<String> callers = new ArrayList<>();
		List<String> callees = new ArrayList<>();
	}
}
