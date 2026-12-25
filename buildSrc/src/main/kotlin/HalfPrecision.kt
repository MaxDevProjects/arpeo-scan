import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Range sur 16 bits les poids d'un réseau ONNX qui en prennent 32 : le fichier est deux fois plus petit. Une conversion
 * placée devant chacun rend des nombres de 32 bits au moment d'ouvrir le réseau, si bien que les calculs ne changent pas,
 * à l'arrondi des poids près (moins d'un millième).
 *
 * Un fichier ONNX est un message Protocol Buffers ; seuls les quelques champs utiles sont compris ici, le reste est recopié.
 */
object HalfPrecision {
    // Champs de ModelProto, GraphProto, TensorProto, NodeProto, AttributeProto et ValueInfoProto (onnx.proto)
    private const val MODEL_GRAPH = 7
    private const val GRAPH_NODE = 1
    private const val GRAPH_INITIALIZER = 5
    private const val GRAPH_INPUT = 11
    private const val TENSOR_TYPE = 2
    private const val TENSOR_NAME = 8
    private const val TENSOR_DATA = 9
    private const val FLOAT = 1L
    private const val HALF = 10L

    /** Les petits tableaux, des réglages plutôt que des poids, restent comme ils sont. */
    private const val MIN_BYTES = 4096

    fun shrink(model: ByteArray): ByteArray = message {
        for (field in Fields(model)) if (field.number == MODEL_GRAPH) bytes(MODEL_GRAPH, graph(field.bytes())) else copy(field)
    }

    private fun graph(graph: ByteArray): ByteArray {
        val shrunk = LinkedHashMap<String, ByteArray>()
        for (field in Fields(graph)) if (field.number == GRAPH_INITIALIZER) halved(field.bytes())?.let { (name, tensor) -> shrunk[name] = tensor }
        return message {
            // Les nœuds doivent être dans l'ordre des calculs : les conversions viennent en premier
            for (name in shrunk.keys) bytes(GRAPH_NODE, cast(name))
            for (field in Fields(graph)) {
                val name = when (field.number) {
                    GRAPH_INITIALIZER -> field.bytes().text(TENSOR_NAME)
                    GRAPH_INPUT -> field.bytes().text(1)
                    else -> null
                }
                if (name == null || name !in shrunk) copy(field) else if (field.number == GRAPH_INITIALIZER) bytes(GRAPH_INITIALIZER, shrunk.getValue(name))
            }
        }
    }

    /** Le nom du tableau [tensor], et sa version sur 16 bits, ou null s'il doit rester tel quel. */
    private fun halved(tensor: ByteArray): Pair<String, ByteArray>? {
        val fields = Fields(tensor).toList()
        val name = tensor.text(TENSOR_NAME) ?: return null
        val data = fields.find { it.number == TENSOR_DATA }?.takeIf { it.end - it.start >= MIN_BYTES } ?: return null
        if (fields.none { it.number == TENSOR_TYPE && it.varint == FLOAT }) return null
        val from = ByteBuffer.wrap(tensor, data.start, data.end - data.start).order(ByteOrder.LITTLE_ENDIAN)
        val to = ByteBuffer.allocate((data.end - data.start) / 2).order(ByteOrder.LITTLE_ENDIAN)
        while (from.hasRemaining()) to.putShort(half(from.getFloat()) ?: return null)
        return name to message {
            for (field in fields) when (field.number) {
                TENSOR_TYPE -> varint(TENSOR_TYPE, HALF)
                TENSOR_NAME -> bytes(TENSOR_NAME, halfName(name).toByteArray())
                TENSOR_DATA -> bytes(TENSOR_DATA, to.array())
                else -> copy(field)
            }
        }
    }

    private fun halfName(name: String) = "${name}_half"

    private fun cast(name: String) = message {
        bytes(1, halfName(name).toByteArray())
        bytes(2, name.toByteArray())
        bytes(4, "Cast".toByteArray())
        bytes(5, message {
            bytes(1, "to".toByteArray())
            varint(3, FLOAT)
            varint(20, 2) // le type de l'attribut : un entier
        })
    }

    /** [value] sur 16 bits, au plus proche, ou null si elle n'y tient pas. */
    fun half(value: Float): Short? {
        val size = abs(value)
        if (!(size < 65520f)) return null
        val sign = value.toRawBits() ushr 16 and 0x8000
        // Sous 2^-14, l'écart entre deux nombres ne diminue plus
        val exponent = maxOf(Math.getExponent(size), -14)
        val mantissa = Math.rint(size.toDouble() * Math.scalb(1.0, 10 - exponent)).toInt()
        // Le bit de tête de la mantisse s'ajoute de lui-même à l'exposant, et de même si l'arrondi l'a fait déborder
        return (sign or ((exponent + 14) shl 10) + mantissa).toShort()
    }

    // --- Protocol Buffers

    private class Field(val source: ByteArray, val number: Int, val wire: Int, /** Son début, étiquette comprise. */ val from: Int, val start: Int, val end: Int, val varint: Long) {
        fun bytes() = source.copyOfRange(start, end)
    }

    private class Fields(private val source: ByteArray) : Iterable<Field> {
        private var at = 0

        private fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                val byte = source[at++].toLong()
                value = value or ((byte and 127) shl shift)
                if (byte >= 0) return value
                shift += 7
            }
        }

        override fun iterator() = iterator {
            at = 0
            while (at < source.size) {
                val from = at
                val tag = varint()
                val number = (tag ushr 3).toInt()
                when (val wire = (tag and 7).toInt()) {
                    0 -> varint().let { yield(Field(source, number, wire, from, from, at, it)) }
                    1, 5 -> {
                        at += if (wire == 1) 8 else 4
                        yield(Field(source, number, wire, from, from, at, 0))
                    }
                    2 -> {
                        val length = varint().toInt()
                        at += length
                        yield(Field(source, number, wire, from, at - length, at, 0))
                    }
                    else -> error("Champ inconnu dans le modèle : $wire")
                }
            }
        }
    }

    private fun ByteArray.text(number: Int) = Fields(this).find { it.number == number }?.bytes()?.decodeToString()

    private class Writer {
        val out = ByteArrayOutputStream()

        private fun raw(value: Long) {
            var rest = value
            while (rest and 127L.inv() != 0L) {
                out.write((rest and 127 or 128).toInt())
                rest = rest ushr 7
            }
            out.write(rest.toInt())
        }

        fun varint(number: Int, value: Long) {
            raw(number.toLong() shl 3)
            raw(value)
        }

        fun bytes(number: Int, value: ByteArray) {
            raw(number.toLong() shl 3 or 2)
            raw(value.size.toLong())
            out.write(value)
        }

        fun copy(field: Field) = out.write(field.source, field.from, field.end - field.from)
    }

    private fun message(write: Writer.() -> Unit): ByteArray = Writer().apply(write).out.toByteArray()
}
