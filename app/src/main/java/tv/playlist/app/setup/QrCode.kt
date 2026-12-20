package tv.playlist.app.setup

/* QR Code, byte mode, error level M, versions 1–10. Same construction as shared/qr.js. */

object QrCode {
    private val ecc = mapOf(
        1 to listOf(intArrayOf(1, 26, 16)),
        2 to listOf(intArrayOf(1, 44, 28)),
        3 to listOf(intArrayOf(1, 70, 44)),
        4 to listOf(intArrayOf(2, 50, 32)),
        5 to listOf(intArrayOf(2, 67, 43)),
        6 to listOf(intArrayOf(4, 43, 27)),
        7 to listOf(intArrayOf(4, 49, 31)),
        8 to listOf(intArrayOf(2, 60, 38), intArrayOf(2, 61, 39)),
        9 to listOf(intArrayOf(3, 58, 36), intArrayOf(2, 59, 37)),
        10 to listOf(intArrayOf(4, 69, 43), intArrayOf(1, 70, 44)),
    )
    private val align = mapOf(
        2 to intArrayOf(6, 18),
        3 to intArrayOf(6, 22),
        4 to intArrayOf(6, 26),
        5 to intArrayOf(6, 30),
        6 to intArrayOf(6, 34),
        7 to intArrayOf(6, 22, 38),
        8 to intArrayOf(6, 24, 42),
        9 to intArrayOf(6, 26, 46),
        10 to intArrayOf(6, 28, 50),
    )
    private val exp = IntArray(512)
    private val log = IntArray(256)
    private val generators = HashMap<Int, IntArray>()

    init {
        var x = 1
        for (i in 0 until 255) {
            exp[i] = x
            log[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11d
        }
        for (i in 255 until 512) exp[i] = exp[i - 255]
    }

    data class Matrix(val size: Int, val modules: Array<IntArray>, val version: Int, val mask: Int)

    fun matrix(text: String): Matrix {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = chooseVersion(bytes.size)
        require(version > 0) { "URL is too long for a QR code" }
        val bits = interleave(dataCodewords(bytes, version), version)
        val grid = functionPatterns(version)
        placeData(grid, bits)
        var best: Array<IntArray>? = null
        var bestScore = Int.MAX_VALUE
        var bestMask = 0
        for (mask in 0 until 8) {
            val modules = applyMask(grid, mask)
            writeFormat(modules, mask)
            writeVersion(modules, version)
            val score = penalty(modules)
            if (score < bestScore) {
                bestScore = score
                best = modules
                bestMask = mask
            }
        }
        val chosen = best ?: error("QR")
        return Matrix(chosen.size, chosen, version, bestMask)
    }

    private fun mul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return exp[log[a] + log[b]]
    }

    private fun generator(nsym: Int): IntArray {
        generators[nsym]?.let { return it }
        var poly = intArrayOf(1)
        for (i in 0 until nsym) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor mul(poly[j], exp[i])
            }
            poly = next
        }
        generators[nsym] = poly
        return poly
    }

    private fun rsRemainder(data: IntArray, nsym: Int): IntArray {
        val gen = generator(nsym)
        val res = IntArray(data.size + nsym)
        data.copyInto(res)
        for (i in data.indices) {
            val coef = res[i]
            if (coef == 0) continue
            for (j in gen.indices) res[i + j] = res[i + j] xor mul(gen[j], coef)
        }
        return res.copyOfRange(data.size, res.size)
    }

    private fun capacity(version: Int): Int =
        ecc.getValue(version).sumOf { it[0] * it[2] }

    private fun chooseVersion(length: Int): Int {
        for (version in 1..10) {
            val countBits = if (version <= 9) 8 else 16
            val bits = 4 + countBits + length * 8
            if (bits <= capacity(version) * 8) return version
        }
        return 0
    }

    private fun pushBits(out: MutableList<Int>, value: Int, length: Int) {
        for (i in length - 1 downTo 0) out.add((value ushr i) and 1)
    }

    private fun dataCodewords(bytes: ByteArray, version: Int): IntArray {
        val bits = ArrayList<Int>()
        pushBits(bits, 0x4, 4)
        pushBits(bits, bytes.size, if (version <= 9) 8 else 16)
        for (byte in bytes) pushBits(bits, byte.toInt() and 0xff, 8)
        val room = capacity(version) * 8
        pushBits(bits, 0, minOf(4, room - bits.size))
        while (bits.size % 8 != 0) bits.add(0)
        var pad = 0xec
        while (bits.size < room) {
            pushBits(bits, pad, 8)
            pad = if (pad == 0xec) 0x11 else 0xec
        }
        return IntArray(bits.size / 8) { index ->
            var value = 0
            for (b in 0 until 8) value = (value shl 1) or bits[index * 8 + b]
            value
        }
    }

    private class Block(val data: IntArray, val ecc: IntArray)

    private fun interleave(codewords: IntArray, version: Int): IntArray {
        val blocks = ArrayList<Block>()
        var offset = 0
        for (group in ecc.getValue(version)) {
            val count = group[0]
            val dataLen = group[2]
            val eccLen = group[1] - group[2]
            repeat(count) {
                val data = codewords.copyOfRange(offset, offset + dataLen)
                offset += dataLen
                blocks.add(Block(data, rsRemainder(data, eccLen)))
            }
        }
        val out = ArrayList<Int>()
        val maxData = blocks.maxOf { it.data.size }
        val maxEcc = blocks.maxOf { it.ecc.size }
        for (k in 0 until maxData) for (block in blocks) if (k < block.data.size) out.add(block.data[k])
        for (k in 0 until maxEcc) for (block in blocks) if (k < block.ecc.size) out.add(block.ecc[k])
        val bits = ArrayList<Int>()
        for (word in out) pushBits(bits, word, 8)
        if (version in 2..6) repeat(7) { bits.add(0) }
        return bits.toIntArray()
    }

    private class Grid(val size: Int) {
        val modules = Array(size) { IntArray(size) }
        val reserved = Array(size) { BooleanArray(size) }
        fun set(r: Int, c: Int, dark: Boolean) {
            modules[r][c] = if (dark) 1 else 0
            reserved[r][c] = true
        }
    }

    private fun finder(grid: Grid, row: Int, col: Int) {
        for (dr in -1..7) for (dc in -1..7) {
            val r = row + dr
            val c = col + dc
            if (r !in 0 until grid.size || c !in 0 until grid.size) continue
            val dist = maxOf(kotlin.math.abs(dr - 3), kotlin.math.abs(dc - 3))
            val on = dr in 0..6 && dc in 0..6 && dist != 2
            if (dr !in 0..6 || dc !in 0..6) grid.set(r, c, false) else grid.set(r, c, on)
        }
    }

    private fun alignment(grid: Grid, row: Int, col: Int) {
        for (dr in -2..2) for (dc in -2..2) {
            val dist = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
            grid.set(row + dr, col + dc, dist != 1)
        }
    }

    private fun functionPatterns(version: Int): Grid {
        val size = 17 + 4 * version
        val grid = Grid(size)
        finder(grid, 0, 0)
        finder(grid, 0, size - 7)
        finder(grid, size - 7, 0)
        for (i in 0 until size) {
            if (!grid.reserved[6][i]) grid.set(6, i, i % 2 == 0)
            if (!grid.reserved[i][6]) grid.set(i, 6, i % 2 == 0)
        }
        val pos = align[version]
        if (pos != null) {
            val min = pos.first()
            val max = pos.last()
            for (a in pos) for (b in pos) {
                val onFinder = (a == min && b == min) || (a == min && b == max) || (a == max && b == min)
                if (!onFinder) alignment(grid, a, b)
            }
        }
        for (i in 0 until 9) {
            if (!grid.reserved[8][i]) grid.reserved[8][i] = true
            if (!grid.reserved[i][8]) grid.reserved[i][8] = true
        }
        for (i in 0 until 8) {
            grid.reserved[8][size - 1 - i] = true
            grid.reserved[size - 1 - i][8] = true
        }
        if (version >= 7) {
            for (r in 0 until 6) for (c in 0 until 3) {
                grid.reserved[r][size - 11 + c] = true
                grid.reserved[size - 11 + c][r] = true
            }
        }
        return grid
    }

    private fun placeData(grid: Grid, bits: IntArray) {
        val size = grid.size
        var index = 0
        var upward = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col--
            for (i in 0 until size) {
                val row = if (upward) size - 1 - i else i
                for (k in 0 until 2) {
                    val c = col - k
                    if (grid.reserved[row][c]) continue
                    grid.modules[row][c] = if (index < bits.size && bits[index] == 1) 1 else 0
                    index++
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun maskOf(mask: Int, row: Int, col: Int): Boolean = when (mask) {
        0 -> (row + col) % 2 == 0
        1 -> row % 2 == 0
        2 -> col % 3 == 0
        3 -> (row + col) % 3 == 0
        4 -> (row / 2 + col / 3) % 2 == 0
        5 -> (row * col) % 2 + (row * col) % 3 == 0
        6 -> ((row * col) % 2 + (row * col) % 3) % 2 == 0
        else -> ((row + col) % 2 + (row * col) % 3) % 2 == 0
    }

    private fun applyMask(grid: Grid, mask: Int): Array<IntArray> {
        val copy = Array(grid.size) { grid.modules[it].copyOf() }
        for (r in 0 until grid.size) for (c in 0 until grid.size) {
            if (grid.reserved[r][c]) continue
            if (maskOf(mask, r, c)) copy[r][c] = copy[r][c] xor 1
        }
        return copy
    }

    private fun formatBits(mask: Int): Int {
        var rem = (mask and 7) shl 10
        for (i in 14 downTo 10) if ((rem ushr i) and 1 == 1) rem = rem xor (0x537 shl (i - 10))
        return ((mask and 7) shl 10 or (rem and 0x3ff)) xor 0x5412
    }

    private fun versionBits(version: Int): Int {
        var rem = version shl 12
        for (i in 17 downTo 12) if ((rem ushr i) and 1 == 1) rem = rem xor (0x1f25 shl (i - 12))
        return (version shl 12) or (rem and 0xfff)
    }

    private fun writeFormat(modules: Array<IntArray>, mask: Int) {
        val size = modules.size
        val bits = formatBits(mask)
        for (i in 0 until 8) {
            val vbit = (bits shr i) and 1
            val hbit = (bits shr (14 - i)) and 1
            val vrow = if (i < 6) i else i + 1
            var hcol = if (i < 6) i else i + 1
            if (i == 6) hcol = 7
            modules[vrow][8] = vbit
            modules[8][hcol] = hbit
            modules[8][size - 1 - i] = vbit
            modules[size - 1 - i][8] = hbit
        }
        modules[size - 8][8] = 1
    }

    private fun writeVersion(modules: Array<IntArray>, version: Int) {
        if (version < 7) return
        val size = modules.size
        val bits = versionBits(version)
        for (i in 0 until 6) {
            val b0 = (bits shr (i * 3)) and 1
            val b1 = (bits shr (i * 3 + 1)) and 1
            val b2 = (bits shr (i * 3 + 2)) and 1
            modules[size - 11][i] = b0
            modules[size - 10][i] = b1
            modules[size - 9][i] = b2
            modules[i][size - 11] = b0
            modules[i][size - 10] = b1
            modules[i][size - 9] = b2
        }
    }

    private fun penalty(modules: Array<IntArray>): Int {
        val size = modules.size
        var score = 0
        for (r in 0 until size) {
            var run = 1
            var color = modules[r][0]
            for (c in 1 until size) {
                if (modules[r][c] == color) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    color = modules[r][c]
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (c in 0 until size) {
            var run = 1
            var color = modules[0][c]
            for (r in 1 until size) {
                if (modules[r][c] == color) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    color = modules[r][c]
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (r in 0 until size - 1) for (c in 0 until size - 1) {
            val v = modules[r][c]
            if (v == modules[r][c + 1] && v == modules[r + 1][c] && v == modules[r + 1][c + 1]) score += 3
        }
        fun finderLike(line: IntArray): Int {
            var extra = 0
            val pattern = intArrayOf(1, 0, 1, 1, 1, 0, 1)
            for (i in 0..line.size - 7) {
                if ((0 until 7).any { line[i + it] != pattern[it] }) continue
                val left = (1..4).all { i - it >= 0 && line[i - it] == 0 }
                val right = (1..4).all { i + 6 + it < line.size && line[i + 6 + it] == 0 }
                if (left || right) extra += 40
            }
            return extra
        }
        for (r in 0 until size) score += finderLike(modules[r])
        for (c in 0 until size) score += finderLike(IntArray(size) { modules[it][c] })
        var dark = 0
        for (r in 0 until size) for (c in 0 until size) dark += modules[r][c]
        val percent = dark * 100.0 / (size * size)
        score += (kotlin.math.abs(percent - 50) / 5).toInt() * 10
        return score
    }
}
