package app.krewd.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CodeHighlightTest {
    private val dir = File("src/main/assets/grammars")
    private val engine = TextMateHighlighter { name -> File(dir, name).takeIf { it.isFile }?.inputStream() }

    private val samples = mapOf(
        "source.shell" to "#!/usr/bin/env bash\nset -e\nfor f in *.txt; do echo \"\$f\" | wc -l; done # count\n",
        "source.python" to "import os\n\n@cache\ndef main(x: int) -> str:\n    \"\"\"Doc.\"\"\"\n    return f\"{x} {os.sep!r}\"  # c\n",
        "source.kotlin" to "package a\n\n@Composable\nfun main(args: Array<String>) {\n    val x = \"hi \$name\" // c\n}\n",
        "source.java" to "public class A { public static void main(String[] a) { System.out.println(\"x\" + 1); } }",
        "source.groovy" to "dependencies {\n    implementation 'a:b:1.0'\n}\n",
        "source.js" to "const x = async (a) => { await fetch(`/api/\${a}`); /* c */ return 1n; };",
        "source.js.jsx" to "export default function A() { return <div className=\"a\">{x}</div>; }",
        "source.ts" to "interface A { b?: number }\nexport const f = <T,>(x: T): T => x;\n",
        "source.tsx" to "const A: React.FC = () => <span>{1}</span>;",
        "source.json" to "{\n  \"a\": [1, true, null, \"s\"]\n}",
        "source.json.comments" to "{ // c\n  \"a\": 1, }",
        "source.json.lines" to "{\"a\":1}\n{\"b\":2}",
        "source.yaml" to "name: ci\non:\n  push:\n    branches: [main] # c\nrun: |\n  echo hi\n",
        "source.toml" to "[tool.uv]\ndev = [\"pytest>=8\"]\nx = 1 # c\n",
        "source.ini" to "[core]\n\teditor = vim ; c\n",
        "source.dotenv" to "KEY=value # c\nexport A=\"b\"\n",
        "source.sql" to "SELECT id, count(*) FROM t WHERE a = 'x' -- c\nGROUP BY 1;",
        "source.diff" to "diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n-old\n+new\n context\n",
        "text.html.basic" to "<!doctype html><html><style>a{color:red}</style><script>let a=1</script><a href=\"x\">t</a></html>",
        "text.xml" to "<?xml version=\"1.0\"?><a b=\"c\"><!-- c --></a>",
        "source.css" to "a:hover { color: #fff; margin: 0 1px !important; }",
        "source.css.scss" to "\$c: red;\n.a { &:hover { color: \$c; } }",
        "source.go" to "package main\n\nimport \"fmt\"\n\nfunc main() { fmt.Println(\"hi\", 1) }",
        "source.rust" to "fn main() { let v: Vec<u8> = vec![1]; println!(\"{:?}\", v); } // c",
        "source.c" to "#include <stdio.h>\nint main(void) { printf(\"%d\\n\", 1); return 0; }",
        "source.cpp" to "#include <vector>\ntemplate<class T> struct A { std::vector<T> v; };\nint main() { auto x = A<int>{}; }",
        "source.cs" to "using System;\nclass A { static void Main() { Console.WriteLine(\$\"{1}\"); } }",
        "source.ruby" to "class A\n  def b(x) = puts \"#{x}\" # c\nend\n",
        "text.html.php" to "<?php\nfunction a(\$b) { echo \"x\$b\"; }\n?>\n<p>hi</p>",
        "source.swift" to "struct A { let b: Int; func c() -> String { \"\\(b)\" } }",
        "source.dockerfile" to "FROM python:3.12\nRUN pip install x # c\nCMD [\"python\"]\n",
        "source.makefile" to "all: build\n\nbuild:\n\t\$(CC) -o x x.c\n",
        "text.html.markdown" to "# Title\n\nSome **bold** and `code`.\n\n```python\nprint(1)\n```\n",
        "source.lua" to "local function a(b) return b .. \"x\" end -- c",
        "source.dart" to "void main() { final a = 'x'; print('\$a'); }",
        "source.powershell" to "Get-ChildItem -Path . | ForEach-Object { Write-Host \$_.Name } # c",
        "source.batchfile" to "@echo off\nset A=1\nREM c\n",
        "source.perl" to "my \$a = \"x\"; print \"\$a\\n\"; # c",
        "source.r" to "f <- function(x) { x + 1 } # c\nprint(f(1))",
        "text.log" to "2026-12-01 12:00:00 ERROR something failed\n2026-12-01 12:00:01 INFO ok",
    )

    @Test
    fun everyGrammarFileDefinesItsScope() {
        for ((scope, name) in GRAMMAR_FILES) {
            val file = File(dir, "$name.tmLanguage.json")
            assertTrue("missing $file", file.isFile)
            val declared = Regex("\"scopeName\"\\s*:\\s*\"([^\"]+)\"").findAll(file.readText()).last().groupValues[1]
            assertEquals("scope of $file", scope, declared)
        }
        val unused = dir.listFiles()!!.map { it.name.removeSuffix(".tmLanguage.json") }.toSet() - GRAMMAR_FILES.values.toSet()
        assertEquals("grammar files nobody can load", emptySet<String>(), unused)
    }

    @Test
    fun everyLanguageHighlightsWithoutErrors() {
        assertEquals("a sample for every language", CodeLanguages.scopes, samples.keys)
        for (dark in listOf(true, false)) for ((scope, code) in samples) {
            val result = engine.highlight(code, scope, dark)
            assertNotNull("no grammar for $scope", result)
            val spans = result!!.spans
            assertTrue("no colours for $scope", spans.isNotEmpty())
            var last = 0
            for (i in spans.indices step 4) {
                assertTrue("span order in $scope", spans[i] >= last && spans[i + 1] > spans[i] && spans[i + 1] <= code.length)
                last = spans[i + 1]
            }
        }
    }

    private fun styleAt(code: String, scope: String, offset: Int): Pair<Int, Int>? {
        val spans = engine.highlight(code, scope, dark = true)!!.spans
        for (i in spans.indices step 4) if (offset >= spans[i] && offset < spans[i + 1]) return spans[i + 2] to spans[i + 3]
        return null
    }

    @Test
    fun tokensGetTheirRoleColours() {
        val code = "def f():\n    return \"s\"  # note\n"
        val keyword = styleAt(code, "source.python", code.indexOf("def"))
        val string = styleAt(code, "source.python", code.indexOf("\"s\"") + 1)
        val comment = styleAt(code, "source.python", code.indexOf("note"))
        assertEquals(0xFFFF7B72.toInt(), keyword?.first)
        assertEquals(0xFFA5D6FF.toInt(), string?.first)
        assertEquals(0xFF8B949E.toInt(), comment?.first)
        assertEquals(STYLE_ITALIC, comment?.second)
        // Plain identifiers keep the text's own colour (no span).
        assertNull(styleAt("x = y\n", "source.python", 0))
    }

    @Test
    fun windowsLineEndsAndOddLinesStayInBounds() {
        val crlf = "a = 1\r\nb = \"x\"\r\n"
        val spans = engine.highlight(crlf, "source.python", dark = false)!!.spans
        for (i in spans.indices step 4) assertTrue(crlf.substring(spans[i], spans[i + 1]).none { it == '\r' || it == '\n' })
        val longLine = "x = \"" + "a".repeat(MAX_LINE_CHARS + 10) + "\"\nprint(1)\n"
        val result = engine.highlight(longLine, "source.python", dark = true)!!
        assertTrue("the line after a skipped long line is still coloured", result.spans.any { it >= longLine.indexOf("print") })
        assertNull("too big to colour", engine.highlight("a".repeat(MAX_CODE_CHARS + 1), "source.python", dark = true))
    }

    @Test
    fun labelsMapToGrammars() {
        assertEquals("source.python", CodeLanguages.scopeFor("py"))
        assertEquals("source.python", CodeLanguages.scopeFor("Python"))
        assertEquals("source.shell", CodeLanguages.scopeFor("console"))
        assertEquals("source.ts", CodeLanguages.scopeFor("language-ts"))
        assertEquals("source.yaml", CodeLanguages.scopeFor("{.yml}"))
        assertNull(CodeLanguages.scopeFor(null))
        assertNull(CodeLanguages.scopeFor("text"))
        assertNull(CodeLanguages.scopeFor("email"))
        assertNull(CodeLanguages.scopeFor(""))
    }

    @Test
    fun spansForOtherTextAreIgnored() {
        val result = engine.highlight("def f(): pass", "source.python", dark = true)
        assertEquals(0, highlightedText("other", result).spanStyles.size)
        assertTrue(highlightedText("def f(): pass", result).spanStyles.isNotEmpty())
    }
}
