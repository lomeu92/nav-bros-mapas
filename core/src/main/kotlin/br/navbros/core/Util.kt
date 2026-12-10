package br.navbros.core

/** Lista de inteiros que cresce sob demanda, sem objetos por elemento. */
class IntList(capacity: Int = 16) {
    var data = IntArray(capacity)
        private set
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(maxOf(16, size * 2))
        data[size++] = v
    }

    operator fun get(i: Int): Int = data[i]
    operator fun set(i: Int, v: Int) { data[i] = v }
    fun truncate(newSize: Int) { size = newSize }
    fun clear() { size = 0 }
    fun toArray(): IntArray = data.copyOf(size)
}

/** Lista de doubles que cresce sob demanda. */
class DoubleList(capacity: Int = 16) {
    var data = DoubleArray(capacity)
        private set
    var size = 0
        private set

    fun add(v: Double) {
        if (size == data.size) data = data.copyOf(maxOf(16, size * 2))
        data[size++] = v
    }

    operator fun get(i: Int): Double = data[i]
    operator fun set(i: Int, v: Double) { data[i] = v }
    fun truncate(newSize: Int) { size = newSize }
    fun toArray(): DoubleArray = data.copyOf(size)
}

/** Fila de prioridade mínima (heap binário) de pares (prioridade, nó). */
class MinHeap(capacity: Int = 1024) {
    private var keys = DoubleArray(capacity)
    private var vals = IntArray(capacity)
    var size = 0
        private set

    fun isEmpty() = size == 0
    fun clear() { size = 0 }

    fun push(key: Double, value: Int) {
        if (size == keys.size) {
            keys = keys.copyOf(size * 2)
            vals = vals.copyOf(size * 2)
        }
        var i = size++
        while (i > 0) {
            val p = (i - 1) ushr 1
            if (keys[p] <= key) break
            keys[i] = keys[p]; vals[i] = vals[p]
            i = p
        }
        keys[i] = key; vals[i] = value
    }

    fun peekKey(): Double = keys[0]

    /** Remove e devolve o valor de menor prioridade. */
    fun pop(): Int {
        val top = vals[0]
        val lastKey = keys[--size]
        val lastVal = vals[size]
        var i = 0
        while (true) {
            var c = 2 * i + 1
            if (c >= size) break
            if (c + 1 < size && keys[c + 1] < keys[c]) c++
            if (keys[c] >= lastKey) break
            keys[i] = keys[c]; vals[i] = vals[c]
            i = c
        }
        if (size > 0) { keys[i] = lastKey; vals[i] = lastVal }
        return top
    }
}
