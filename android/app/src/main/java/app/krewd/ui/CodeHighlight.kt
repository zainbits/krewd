package app.krewd.ui

import android.content.Context
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.textmate.grammar.Grammar
import dev.textmate.grammar.tokenize.StateStack
import dev.textmate.registry.Registry
import dev.textmate.grammar.raw.GrammarReader
import dev.textmate.theme.Theme
import dev.textmate.theme.ThemeReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.InputStream

/*
 * Syntax colours for code blocks in chats and Markdown previews.
 *
 * The tokenizer is kotlin-textmate (a Kotlin port of VS Code's vscode-textmate) running the same TextMate grammars
 * VS Code ships (assets/grammars, licences in android/licenses/textmate-grammars.md). It runs on the phone, off the
 * main thread, on one serial lane, so at most one core works at a time; a block is coloured once (when its fence is
 * closed) and the result is cached by language, theme and text, so scrolling back or a recomposition costs nothing.
 * Grammars load only when a block of that language first appears.
 *
 * File changes (DiffView.kt) are coloured by the same engine, lane and cache, by the changed file's name.
 *
 * Plain text, unknown languages and blocks without a language are left as they are (drafts to copy stay plain).
 * Anything that goes wrong falls back to plain text: highlighting is decoration, never a reason to lose the code.
 */

/** Spans for one text, packed as [start, end, argb, flags] quadruples. */
internal class Highlighted(val code: String, val spans: IntArray)

internal const val STYLE_ITALIC = 1
internal const val STYLE_BOLD = 2

/** Language labels people and agents write after ``` mapped to TextMate scope names. */
internal object CodeLanguages {
    private val aliases: Map<String, String> = buildMap {
        fun add(scope: String, vararg names: String) = names.forEach { put(it, scope) }
        add("source.shell", "sh", "bash", "zsh", "shell", "shellscript", "console", "shell-session", "shellsession", "terminal", "ksh", "fish")
        add("source.python", "python", "py", "python3", "py3", "gyp", "pyi")
        add("source.kotlin", "kotlin", "kt", "kts")
        add("source.java", "java")
        add("source.groovy", "groovy", "gradle")
        add("source.js", "javascript", "js", "mjs", "cjs", "node")
        add("source.js.jsx", "jsx")
        add("source.ts", "typescript", "ts", "mts", "cts")
        add("source.tsx", "tsx")
        add("source.json", "json", "json5", "geojson", "webmanifest")
        add("source.json.comments", "jsonc")
        add("source.json.lines", "jsonl", "ndjson")
        add("source.yaml", "yaml", "yml")
        add("source.toml", "toml")
        add("source.ini", "ini", "conf", "cfg", "properties", "editorconfig", "gitconfig")
        add("source.dotenv", "env", "dotenv")
        add("source.sql", "sql", "psql", "postgres", "postgresql", "mysql", "sqlite", "plsql")
        add("source.diff", "diff", "patch", "udiff")
        add("text.html.basic", "html", "htm", "xhtml")
        add("text.xml", "xml", "svg", "plist", "xsd", "rss", "atom")
        add("source.css", "css")
        add("source.css.scss", "scss", "sass")
        add("source.go", "go", "golang")
        add("source.rust", "rust", "rs")
        add("source.c", "c", "h")
        add("source.cpp", "cpp", "c++", "cc", "cxx", "hpp", "hh", "hxx")
        add("source.cs", "csharp", "cs", "c#")
        add("source.ruby", "ruby", "rb", "gemfile", "rake")
        add("text.html.php", "php")
        add("source.swift", "swift")
        add("source.dockerfile", "dockerfile", "docker", "containerfile")
        add("source.makefile", "makefile", "make", "mk")
        add("text.html.markdown", "markdown", "md", "mdx")
        add("source.lua", "lua")
        add("source.dart", "dart")
        add("source.powershell", "powershell", "ps1", "pwsh", "ps")
        add("source.batchfile", "bat", "batch", "cmd")
        add("source.perl", "perl", "pl", "pm")
        add("source.r", "r")
        add("text.log", "log", "logs")
    }

    /** Every scope a label can name (for tests). */
    val scopes: Set<String> get() = aliases.values.toSet()

    /** The grammar scope for a fence's language label, or null for plain text and unknown languages. */
    fun scopeFor(language: String?): String? {
        val label = language?.trim()?.lowercase()?.removePrefix("{")?.removePrefix(".")?.removeSuffix("}") ?: return null
        return aliases[label] ?: aliases[label.substringAfterLast('.')] // "language-python", "file.py"
            ?: aliases[label.substringAfter("language-")]
    }
}

/** Grammar files in assets/grammars by the scope they define (checked against the files by CodeHighlightTest). */
internal val GRAMMAR_FILES: Map<String, String> = mapOf(
    "source.batchfile" to "batchfile",
    "source.c" to "c",
    "source.cpp" to "cpp",
    "source.cpp.embedded.macro" to "cpp.embedded.macro",
    "source.cs" to "csharp",
    "source.css" to "css",
    "source.dart" to "dart",
    "source.diff" to "diff",
    "source.dockerfile" to "docker",
    "source.dotenv" to "dotenv",
    "source.go" to "go",
    "source.groovy" to "groovy",
    "text.html.basic" to "html",
    "source.ini" to "ini",
    "source.java" to "java",
    "source.js" to "JavaScript",
    "source.js.jsx" to "JavaScriptReact",
    "source.json" to "JSON",
    "source.json.comments" to "JSONC",
    "source.json.lines" to "JSONL",
    "source.kotlin" to "kotlin",
    "text.log" to "log",
    "source.lua" to "lua",
    "source.makefile" to "make",
    "text.html.markdown" to "markdown",
    "source.perl" to "perl",
    "source.php" to "php",
    "text.html.php" to "php-html",
    "source.powershell" to "powershell",
    "source.python" to "MagicPython",
    "source.regexp.python" to "MagicRegExp",
    "source.r" to "r",
    "source.ruby" to "ruby",
    "source.rust" to "rust",
    "source.css.scss" to "scss",
    "source.sassdoc" to "sassdoc",
    "source.shell" to "shell-unix-bash",
    "source.sql" to "sql",
    "source.swift" to "swift",
    "source.toml" to "toml",
    "source.ts" to "TypeScript",
    "source.tsx" to "TypeScriptReact",
    "text.xml" to "xml",
    "source.yaml" to "yaml",
    "source.yaml.1.0" to "yaml-1.0",
    "source.yaml.1.1" to "yaml-1.1",
    "source.yaml.1.2" to "yaml-1.2",
    "source.yaml.1.3" to "yaml-1.3",
    "source.yaml.embedded" to "yaml-embedded",
)

/** Token colours: GitHub's Primer syntax palette, readable on the app's light and dark surfaces. */
private fun themeJson(dark: Boolean): String {
    fun c(darkHex: String, lightHex: String) = if (dark) darkHex else lightHex
    val comment = c("#8B949E", "#6E7781")
    val keyword = c("#FF7B72", "#CF222E")
    val string = c("#A5D6FF", "#0A3069")
    val constant = c("#79C0FF", "#0550AE")
    val function = c("#D2A8FF", "#8250DF")
    val type = c("#FFA657", "#953800")
    val tag = c("#7EE787", "#116329")
    val deleted = c("#FFA198", "#82071E")
    val rules = listOf(
        listOf("comment", "punctuation.definition.comment", "string.comment") to (comment to "italic"),
        listOf("keyword", "storage", "storage.type", "storage.modifier", "keyword.operator.new", "keyword.operator.expression",
            "keyword.operator.logical.python", "variable.language.this", "variable.language.self", "variable.language.super") to (keyword to ""),
        listOf("string", "punctuation.definition.string", "string.quoted", "string.template", "string.unquoted.heredoc",
            "markup.inline.raw", "markup.fenced_code") to (string to ""),
        listOf("string.regexp", "constant.character.escape", "constant.other.placeholder", "string.unquoted.cdata") to (tag to ""),
        listOf("constant", "constant.numeric", "constant.language", "constant.character", "support.constant",
            "variable.other.constant", "variable.other.enummember", "entity.other.attribute-name", "variable.other.env",
            "support.type.property-name", "meta.object-literal.key", "entity.name.tag.yaml", "variable.other.readwrite.alias",
            "keyword.other.unit", "punctuation.definition.variable", "variable.other.normal.shell") to (constant to ""),
        listOf("entity.name.function", "support.function", "meta.function-call.generic", "entity.name.function.member",
            "support.function.builtin", "meta.diff.range", "meta.diff.header", "meta.diff.index") to (function to ""),
        listOf("entity.name.type", "entity.name.class", "entity.name.namespace", "support.class", "support.type",
            "entity.other.inherited-class", "entity.name.section", "storage.type.annotation", "meta.decorator",
            "entity.name.function.decorator", "punctuation.definition.annotation", "variable.parameter") to (type to ""),
        listOf("entity.name.tag", "markup.inserted", "punctuation.definition.inserted", "meta.property-name",
            "support.type.property-name.css", "entity.name.label") to (tag to ""),
        listOf("markup.deleted", "punctuation.definition.deleted", "invalid", "invalid.illegal") to (deleted to ""),
        listOf("markup.heading", "punctuation.definition.heading", "entity.name.section.markdown") to (constant to "bold"),
        listOf("markup.bold") to (DEFAULT_HEX to "bold"),
        listOf("markup.italic") to (DEFAULT_HEX to "italic"),
        listOf("markup.underline.link", "string.other.link") to (string to ""),
        listOf("markup.quote") to (tag to ""),
        listOf("markup.list.numbered", "markup.list.unnumbered", "punctuation.definition.list") to (type to ""),
    )
    return buildString {
        append("""{"name":"krewd-${if (dark) "dark" else "light"}","colors":{"editor.foreground":"$DEFAULT_HEX","editor.background":"#00000000"},"tokenColors":[""")
        rules.forEachIndexed { i, (scopes, style) ->
            if (i > 0) append(',')
            append("""{"scope":[""").append(scopes.joinToString(",") { "\"$it\"" }).append("""],"settings":{"foreground":"${style.first}"""")
            if (style.second.isNotEmpty()) append(""","fontStyle":"${style.second}"""")
            append("}}")
        }
        append("]}")
    }
}

/** The text's own colour: tokens in it get no span, so they follow the app's theme. */
private const val DEFAULT_HEX = "#010203"
private const val DEFAULT_ARGB = 0xFF010203.toInt()

/**
 * Bounds that keep one odd block (a minified file, a giant log, a grammar that backtracks badly) from costing more
 * than a moment of CPU. A normal 200-line block takes about 15 ms once its grammar is compiled; the budget is only a
 * guard, and past it the rest of the block stays plain.
 */
internal const val MAX_CODE_CHARS = 120_000
internal const val MAX_LINE_CHARS = 2_000
internal const val BUDGET_MS = 1_500L

/**
 * The tokenizer side, without Android, so unit tests run it on the JVM. Not thread-safe (kotlin-textmate's
 * Registry and Grammar are not): use it from one thread at a time.
 */
internal class TextMateHighlighter(private val open: (String) -> InputStream?) {
    private val registry = Registry({ scope ->
        GRAMMAR_FILES[scope]?.let { name -> open("$name.tmLanguage.json")?.use(GrammarReader::readGrammar) }
    })
    private val grammars = HashMap<String, Grammar?>()
    private val themes = HashMap<Boolean, Theme>()
    private val styleCache = HashMap<Boolean, HashMap<List<String>, Long>>()

    /** Spans for [code] in [scope], or null when there is no grammar for it. Throws if the grammar is broken. */
    fun highlight(code: String, scope: String, dark: Boolean, active: () -> Boolean = { true }): Highlighted? {
        if (code.length > MAX_CODE_CHARS) return null
        val grammar = grammars.getOrPut(scope) { registry.loadGrammar(scope) } ?: return null
        val theme = themes.getOrPut(dark) { ThemeReader.readTheme(themeJson(dark).byteInputStream()) }
        val styles = styleCache.getOrPut(dark) { HashMap() }
        grammar.tokenizeLine("") // compiles the grammar once (a few hundred ms), outside the budget below
        val deadline = System.nanoTime() + BUDGET_MS * 1_000_000
        val out = IntList()
        var state: StateStack? = null
        var lineStart = 0
        while (lineStart <= code.length) {
            if (!active() || System.nanoTime() > deadline) break
            val newline = code.indexOf('\n', lineStart).let { if (it < 0) code.length else it }
            val lineEnd = if (newline > lineStart && code[newline - 1] == '\r') newline - 1 else newline
            if (lineEnd - lineStart <= MAX_LINE_CHARS) {
                val result = grammar.tokenizeLine(code.substring(lineStart, lineEnd), state)
                state = result.ruleStack
                for (token in result.tokens) {
                    val start = lineStart + token.startIndex
                    val end = minOf(lineStart + token.endIndex, lineEnd)
                    if (end <= start) continue
                    val packed = styles.getOrPut(token.scopes) { pack(theme, token.scopes) }
                    if (packed == NO_STYLE) continue
                    out.addSpan(start, end, packed.toInt(), (packed ushr 32).toInt())
                }
            }
            lineStart = newline + 1
        }
        return Highlighted(code, out.toArray())
    }
}

/** A scope stack's style as argb (low 32 bits) and flags (high bits), or [NO_STYLE] for the text's own colour. */
private const val NO_STYLE = Long.MIN_VALUE
private fun pack(theme: Theme, scopes: List<String>): Long {
    val style = theme.match(scopes)
    val argb = style.foreground.toInt() or 0xFF000000.toInt()
    var flags = 0L
    if (dev.textmate.theme.FontStyle.ITALIC in style.fontStyle) flags = flags or STYLE_ITALIC.toLong()
    if (dev.textmate.theme.FontStyle.BOLD in style.fontStyle) flags = flags or STYLE_BOLD.toLong()
    if (argb == DEFAULT_ARGB && flags == 0L) return NO_STYLE
    return (flags shl 32) or (argb.toLong() and 0xFFFFFFFFL)
}

private class IntList {
    private var data = IntArray(256)
    private var size = 0
    fun addSpan(start: Int, end: Int, argb: Int, flags: Int) {
        // Neighbouring tokens with the same style become one span: fewer spans to lay out.
        if (size >= 4 && data[size - 3] == start && data[size - 2] == argb && data[size - 1] == flags) {
            data[size - 3] = end
            return
        }
        if (size + 4 > data.size) data = data.copyOf(data.size * 2)
        data[size] = start; data[size + 1] = end; data[size + 2] = argb; data[size + 3] = flags
        size += 4
    }
    fun toArray(): IntArray = data.copyOf(size)
}

/** The app's side: assets, one serial background lane, a small cache, and fallbacks. */
internal object CodeHighlight {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val lane = Dispatchers.Default.limitedParallelism(1)
    private var engine: TextMateHighlighter? = null
    private val failed = HashSet<String>()
    private const val CACHE_SIZE = 200

    private data class Key(val scope: String, val dark: Boolean, val code: String)
    private val cache = object : LinkedHashMap<Key, Highlighted>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Highlighted>) = size > CACHE_SIZE
    }

    /** A result already worked out, so a block scrolled back into view is coloured in its first frame. */
    fun cached(code: String, scope: String?, dark: Boolean): Highlighted? =
        if (scope == null) null else synchronized(cache) { cache[Key(scope, dark, code)] }

    suspend fun highlight(context: Context, code: String, scope: String, dark: Boolean): Highlighted? {
        cached(code, scope, dark)?.let { return it }
        return work(context, scope, Key(scope, dark, code)) { engine, active -> engine.highlight(code, scope, dark, active) }
    }

    /** A file change's colours (DiffModel.kt), kept by its patch: [Highlighted.code] is the rows' text. */
    fun cachedDiff(patch: String, scope: String?, dark: Boolean): Highlighted? =
        if (scope == null) null else synchronized(cache) { cache[Key(DIFF + scope, dark, patch)] }

    suspend fun highlightDiff(context: Context, patch: String, rows: DiffRows, scope: String, dark: Boolean): Highlighted? {
        cachedDiff(patch, scope, dark)?.let { return it }
        if (rows.text.length > MAX_CODE_CHARS) return null
        return work(context, scope, Key(DIFF + scope, dark, patch)) { engine, active ->
            val deadline = System.nanoTime() + BUDGET_MS * 1_000_000 // for the whole change, however many hunks
            diffSpans(engine, rows, scope, dark) { active() && System.nanoTime() < deadline }?.let { Highlighted(rows.text, it) }
        }
    }

    private const val DIFF = "diff:"

    /** Runs [block] on the lane with the engine, keeps its result under [key], and turns any failure into plain text. */
    private suspend fun work(context: Context, scope: String, key: Key, block: (TextMateHighlighter, () -> Boolean) -> Highlighted?): Highlighted? {
        val assets = context.applicationContext.assets
        return withContext(lane) {
            if (scope in failed) return@withContext null
            val job = currentCoroutineContext()
            val result = try {
                val e = engine ?: TextMateHighlighter { name ->
                    runCatching { assets.open("grammars/$name") }.getOrNull()
                }.also { engine = it }
                block(e) { job.isActive }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // A grammar the port cannot run (or a pathological input): plain text from now on for this language.
                Log.w("Krewd", "code highlighting failed for $scope; showing plain text", e)
                failed += scope
                null
            }
            if (result != null && job.isActive) synchronized(cache) { cache[key] = result }
            result
        }
    }
}

/** [code] with the colours in [highlighted], if they were worked out for this exact text. */
internal fun highlightedText(code: String, highlighted: Highlighted?): AnnotatedString {
    if (highlighted == null || highlighted.code != code || highlighted.spans.isEmpty()) return AnnotatedString(code)
    val spans = highlighted.spans
    return AnnotatedString.Builder(code).apply {
        var i = 0
        while (i + 3 < spans.size) {
            val start = spans[i].coerceIn(0, code.length)
            val end = spans[i + 1].coerceIn(start, code.length)
            val flags = spans[i + 3]
            val argb = spans[i + 2]
            if (end > start) addStyle(
                SpanStyle(
                    color = if ((argb or 0xFF000000.toInt()) == DEFAULT_ARGB) Color.Unspecified else Color(argb or 0xFF000000.toInt()),
                    fontStyle = if (flags and STYLE_ITALIC != 0) FontStyle.Italic else null,
                    fontWeight = if (flags and STYLE_BOLD != 0) FontWeight.SemiBold else null,
                ),
                start, end,
            )
            i += 4
        }
    }.toAnnotatedString()
}
