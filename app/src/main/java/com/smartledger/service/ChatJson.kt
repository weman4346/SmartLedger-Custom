package com.smartledger.service

/** Android 的 org.json 在本地 JVM 测试中只有桩实现。限制嵌套深度并严格读取首条回复。 */
internal class ChatJson(private val input: String) {
    companion object {
        fun quote(text: String) = buildString {
            append('"')
            for (c in text) when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
            append('"')
        }
        private val number = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")
    }

    private var index = 0

    fun content(): String? = runCatching {
        val root = value(0) as Map<*, *>
        whitespace()
        require(index == input.length && "error" !in root)
        val choice = (root["choices"] as List<*>).first() as Map<*, *>
        val message = choice["message"] as Map<*, *>
        (message["content"] as String).trim().ifEmpty { null }
    }.getOrNull()

    private fun whitespace() {
        while (index < input.length && input[index] in " \t\r\n") index++
    }

    private fun consume(c: Char): Boolean {
        whitespace()
        if (input.getOrNull(index) != c) return false
        index++
        return true
    }

    private fun value(depth: Int): Any? {
        require(depth <= 32)
        whitespace()
        return when (input[index]) {
            '"' -> string()
            '{' -> {
                index++
                val result = mutableMapOf<String, Any?>()
                if (!consume('}')) {
                    do {
                        val key = string()
                        require(key !in result && consume(':'))
                        result[key] = value(depth + 1)
                    } while (consume(','))
                    require(consume('}'))
                }
                result
            }
            '[' -> {
                index++
                val result = mutableListOf<Any?>()
                if (!consume(']')) {
                    do { result.add(value(depth + 1)) } while (consume(','))
                    require(consume(']'))
                }
                result
            }
            else -> {
                val start = index
                while (index < input.length && input[index] !in " \n\t\r,]}") index++
                val token = input.substring(start, index)
                require(token == "null" || token == "true" || token == "false" || number.matches(token))
                null // 其余标量不作为文本接受
            }
        }
    }

    private fun string(): String = buildString {
        require(consume('"'))
        while (true) {
            val c = input[index++]
            require(c >= ' ')
            when (c) {
                '"' -> break
                '\\' -> when (val escaped = input[index++]) {
                    '"', '\\', '/' -> append(escaped)
                    'b' -> append('\b')
                    'f' -> append('\u000c')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'u' -> {
                        var code = 0
                        repeat(4) { code = code * 16 + input[index++].digitToInt(16) }
                        append(code.toChar())
                    }
                    else -> error("Invalid JSON escape")
                }
                else -> append(c)
            }
        }
    }
}
