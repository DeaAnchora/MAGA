package io.maga.hyperos.interconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class InterconnectDexScannerTest {
    @Test
    fun scansMiShareTapShareMethodsByStringAnchors() {
        val dex = SyntheticDexBuilder()
            .addClass(
                descriptor = "La/b;",
                superDescriptor = "Ljava/lang/Object;",
                methods = listOf(
                    SyntheticMethod(
                        name = "x",
                        returnType = "Z",
                        paramTypes = emptyList(),
                        isStatic = true,
                        constStrings = listOf(
                            "TapShareSupportDeviceUtil",
                            "internation rom, check device support white list!",
                        ),
                    ),
                ),
            )
            .addClass(
                descriptor = "La/c;",
                superDescriptor = "Ljava/lang/Object;",
                methods = listOf(
                    SyntheticMethod(
                        name = "y",
                        returnType = "Z",
                        paramTypes = emptyList(),
                        isStatic = true,
                        constStrings = listOf(
                            "RegionUtil",
                            "is region support tap share: ",
                        ),
                    ),
                    SyntheticMethod(
                        name = "unrelated",
                        returnType = "Z",
                        paramTypes = emptyList(),
                        isStatic = true,
                        constStrings = listOf("RegionUtil"),
                    ),
                ),
            )
            .build()

        val result = InterconnectDexScanner.scanMiShareDexBuffers(
            listOf(InterconnectDexScanner.DexSlice(dex, 0, dex.size)),
        )
        assertEquals(2, result.tapShareMethods.size)
        assertTrue(result.tapShareMethods.contains(InterconnectDexScanner.MethodTarget("a.b", "x", "()Z")))
        assertTrue(result.tapShareMethods.contains(InterconnectDexScanner.MethodTarget("a.c", "y", "()Z")))
    }

    @Test
    fun scansMirrorCheckRemoteDeviceStatusAndTrustCallbacks() {
        val dex = SyntheticDexBuilder()
            .addClass(
                descriptor = "Lc5/w;",
                superDescriptor = "Ljava/lang/Object;",
                methods = listOf(
                    SyntheticMethod(
                        name = "z",
                        returnType = "V",
                        paramTypes = listOf(
                            "Ljava/lang/String;",
                            "Ljava/lang/Runnable;",
                            "Ljava/lang/String;",
                            "I",
                            "Ljava/lang/String;",
                        ),
                        isStatic = true,
                        constStrings = listOf(
                            "checkRemoteDeviceStatus result ",
                            "dangerous device ",
                        ),
                    ),
                ),
            )
            .addClass(
                descriptor = "Lcom/xiaomi/trustservice/IMiDeviceStatusCallback\$Stub;",
                superDescriptor = "Landroid/os/Binder;",
                interfaces = listOf("Lcom/xiaomi/trustservice/IMiDeviceStatusCallback;"),
                accessFlags = 0x0401, // public abstract
                methods = emptyList(),
            )
            .addClass(
                descriptor = "Lc5/w\$j;",
                superDescriptor = "Lcom/xiaomi/trustservice/IMiDeviceStatusCallback\$Stub;",
                methods = listOf(
                    SyntheticMethod(
                        name = "onResult",
                        returnType = "V",
                        paramTypes = listOf("Ljava/lang/String;", "I", "Ljava/lang/String;"),
                        isStatic = false,
                        constStrings = emptyList(),
                    ),
                ),
            )
            .build()

        val result = InterconnectDexScanner.scanMirrorRiskDexBuffers(
            listOf(InterconnectDexScanner.DexSlice(dex, 0, dex.size)),
        )
        assertEquals(
            listOf(
                InterconnectDexScanner.MethodTarget(
                    "c5.w",
                    "z",
                    "(Ljava/lang/String;Ljava/lang/Runnable;Ljava/lang/String;ILjava/lang/String;)V",
                ),
            ),
            result.checkStatusMethods,
        )
        assertEquals(
            listOf(
                InterconnectDexScanner.MethodTarget(
                    "c5.w\$j",
                    "onResult",
                    "(Ljava/lang/String;ILjava/lang/String;)V",
                ),
            ),
            result.callbackOnResultMethods,
        )
    }

    private data class SyntheticMethod(
        val name: String,
        val returnType: String,
        val paramTypes: List<String>,
        val isStatic: Boolean,
        val constStrings: List<String>,
    )

    private data class SyntheticClass(
        val descriptor: String,
        val superDescriptor: String,
        val interfaces: List<String>,
        val accessFlags: Int,
        val methods: List<SyntheticMethod>,
    )

    /** Minimal valid DEX 035 builder for unit-testing `InterconnectDexScanner` on JVM. */
    private class SyntheticDexBuilder {
        private val classes = ArrayList<SyntheticClass>()

        fun addClass(
            descriptor: String,
            superDescriptor: String,
            interfaces: List<String> = emptyList(),
            accessFlags: Int = 0x0001,
            methods: List<SyntheticMethod>,
        ): SyntheticDexBuilder {
            classes += SyntheticClass(descriptor, superDescriptor, interfaces, accessFlags, methods)
            return this
        }

        fun build(): ByteArray {
            val allStrings = sortedSetOf<String>()
            val allTypes = sortedSetOf<String>()
            val allProtos = sortedSetOf<ProtoKey>()
            val allMethodKeys = sortedSetOf<MethodKey>()

            for (c in classes) {
                allTypes += c.descriptor
                allTypes += c.superDescriptor
                allTypes.addAll(c.interfaces)
                for (m in c.methods) {
                    allStrings += m.name
                    allStrings.addAll(m.constStrings)
                    allTypes += m.returnType
                    allTypes.addAll(m.paramTypes)
                    val shorty = buildString {
                        append(shortyChar(m.returnType))
                        for (p in m.paramTypes) append(shortyChar(p))
                    }
                    allStrings += shorty
                    val pk = ProtoKey(shorty, m.returnType, m.paramTypes)
                    allProtos += pk
                    allMethodKeys += MethodKey(c.descriptor, pk, m.name)
                }
            }
            allStrings.addAll(allTypes)

            val stringList = allStrings.toList()
            val stringIdx = stringList.withIndex().associate { it.value to it.index }
            val typeList = allTypes.toList().sortedBy { stringIdx[it]!! }
            val typeIdx = typeList.withIndex().associate { it.value to it.index }
            val protoList = allProtos.toList()
            val protoIdx = protoList.withIndex().associate { it.value to it.index }
            val methodList = allMethodKeys.toList()
            val methodIdx = methodList.withIndex().associate { it.value to it.index }

            val headerSize = 0x70
            val stringIdsOff = headerSize
            val typeIdsOff = stringIdsOff + stringList.size * 4
            val protoIdsOff = typeIdsOff + typeList.size * 4
            val methodIdsOff = protoIdsOff + protoList.size * 12
            val classDefsOff = methodIdsOff + methodList.size * 8
            val dataStart = align4(classDefsOff + classes.size * 32)

            val dataBuf = ByteArrayOutputStream()
            fun dataOffset(): Int = dataStart + dataBuf.size()
            fun alignData4() {
                while ((dataStart + dataBuf.size()) % 4 != 0) dataBuf.write(0)
            }

            // Write string_data_item entries
            val stringDataOffsets = IntArray(stringList.size)
            for ((i, s) in stringList.withIndex()) {
                stringDataOffsets[i] = dataOffset()
                writeUleb128(dataBuf, s.length)
                dataBuf.write(s.toByteArray(Charsets.UTF_8))
                dataBuf.write(0)
            }

            // Write proto parameter type_lists
            val protoParamOffsets = IntArray(protoList.size)
            for ((i, proto) in protoList.withIndex()) {
                if (proto.paramTypes.isEmpty()) {
                    protoParamOffsets[i] = 0
                } else {
                    alignData4()
                    protoParamOffsets[i] = dataOffset()
                    writeU32(dataBuf, proto.paramTypes.size)
                    for (pt in proto.paramTypes) {
                        writeU16(dataBuf, typeIdx[pt]!!)
                    }
                }
            }

            // Write class interface type_lists
            val classIfaceOffsets = IntArray(classes.size)
            for ((i, c) in classes.withIndex()) {
                if (c.interfaces.isEmpty()) {
                    classIfaceOffsets[i] = 0
                } else {
                    alignData4()
                    classIfaceOffsets[i] = dataOffset()
                    writeU32(dataBuf, c.interfaces.size)
                    for (ifc in c.interfaces) {
                        writeU16(dataBuf, typeIdx[ifc]!!)
                    }
                }
            }

            // Write code_items & class_data_items
            val classDataOffsets = IntArray(classes.size)
            for ((ci, c) in classes.withIndex()) {
                if (c.methods.isEmpty()) {
                    classDataOffsets[ci] = 0
                    continue
                }
                val direct = ArrayList<Pair<Int, Pair<Int, Int>>>()
                val virtual = ArrayList<Pair<Int, Pair<Int, Int>>>()

                for (m in c.methods) {
                    alignData4()
                    val codeOff = dataOffset()
                    // Code: const-string v0, strIdx (2 units each) + return/return-void (1 unit)
                    val insns = ArrayList<Int>()
                    for (cs in m.constStrings) {
                        insns += 0x001A // const-string v0, @BBBB
                        insns += stringIdx[cs]!!
                    }
                    insns += if (m.returnType == "V") 0x000E else 0x000F // return-void / return v0

                    writeU16(dataBuf, 2) // registers_size
                    writeU16(dataBuf, 0) // ins_size
                    writeU16(dataBuf, 0) // outs_size
                    writeU16(dataBuf, 0) // tries_size
                    writeU32(dataBuf, 0) // debug_info_off
                    writeU32(dataBuf, insns.size) // insns_size
                    for (u in insns) writeU16(dataBuf, u)

                    val shorty = buildString {
                        append(shortyChar(m.returnType))
                        for (p in m.paramTypes) append(shortyChar(p))
                    }
                    val mIdx = methodIdx[MethodKey(c.descriptor, ProtoKey(shorty, m.returnType, m.paramTypes), m.name)]!!
                    val flags = if (m.isStatic) 0x0009 else 0x0001
                    if (m.isStatic) {
                        direct += mIdx to (flags to codeOff)
                    } else {
                        virtual += mIdx to (flags to codeOff)
                    }
                }
                direct.sortBy { it.first }
                virtual.sortBy { it.first }

                classDataOffsets[ci] = dataOffset()
                writeUleb128(dataBuf, 0) // static_fields_size
                writeUleb128(dataBuf, 0) // instance_fields_size
                writeUleb128(dataBuf, direct.size)
                writeUleb128(dataBuf, virtual.size)
                var prev = 0
                for ((idx, pair) in direct) {
                    writeUleb128(dataBuf, idx - prev)
                    prev = idx
                    writeUleb128(dataBuf, pair.first)
                    writeUleb128(dataBuf, pair.second)
                }
                prev = 0
                for ((idx, pair) in virtual) {
                    writeUleb128(dataBuf, idx - prev)
                    prev = idx
                    writeUleb128(dataBuf, pair.first)
                    writeUleb128(dataBuf, pair.second)
                }
            }

            alignData4()
            val totalSize = dataStart + dataBuf.size()
            val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

            // Header
            buf.put("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
            buf.position(0x20)
            buf.putInt(totalSize)
            buf.putInt(headerSize)
            buf.putInt(0x12345678)
            buf.position(0x38)
            buf.putInt(stringList.size); buf.putInt(if (stringList.isEmpty()) 0 else stringIdsOff)
            buf.putInt(typeList.size); buf.putInt(if (typeList.isEmpty()) 0 else typeIdsOff)
            buf.putInt(protoList.size); buf.putInt(if (protoList.isEmpty()) 0 else protoIdsOff)
            buf.putInt(0); buf.putInt(0) // field_ids
            buf.putInt(methodList.size); buf.putInt(if (methodList.isEmpty()) 0 else methodIdsOff)
            buf.putInt(classes.size); buf.putInt(if (classes.isEmpty()) 0 else classDefsOff)
            buf.putInt(dataBuf.size()); buf.putInt(dataStart)

            buf.position(stringIdsOff)
            for (off in stringDataOffsets) buf.putInt(off)

            buf.position(typeIdsOff)
            for (t in typeList) buf.putInt(stringIdx[t]!!)

            buf.position(protoIdsOff)
            for ((i, p) in protoList.withIndex()) {
                buf.putInt(stringIdx[p.shorty]!!)
                buf.putInt(typeIdx[p.returnType]!!)
                buf.putInt(protoParamOffsets[i])
            }

            buf.position(methodIdsOff)
            for (mk in methodList) {
                buf.putShort(typeIdx[mk.owner]!!.toShort())
                buf.putShort(protoIdx[mk.proto]!!.toShort())
                buf.putInt(stringIdx[mk.name]!!)
            }

            buf.position(classDefsOff)
            for ((i, c) in classes.withIndex()) {
                buf.putInt(typeIdx[c.descriptor]!!)
                buf.putInt(c.accessFlags)
                buf.putInt(typeIdx[c.superDescriptor]!!)
                buf.putInt(classIfaceOffsets[i])
                buf.putInt(-1) // source_file_idx
                buf.putInt(0)  // annotations_off
                buf.putInt(classDataOffsets[i])
                buf.putInt(0)  // static_values_off
            }

            buf.position(dataStart)
            buf.put(dataBuf.toByteArray())
            return buf.array()
        }

        private data class ProtoKey(
            val shorty: String,
            val returnType: String,
            val paramTypes: List<String>,
        ) : Comparable<ProtoKey> {
            override fun compareTo(other: ProtoKey): Int {
                val r = returnType.compareTo(other.returnType)
                if (r != 0) return r
                return paramTypes.joinToString(",").compareTo(other.paramTypes.joinToString(","))
            }
        }

        private data class MethodKey(
            val owner: String,
            val proto: ProtoKey,
            val name: String,
        ) : Comparable<MethodKey> {
            override fun compareTo(other: MethodKey): Int {
                val o = owner.compareTo(other.owner)
                if (o != 0) return o
                val n = name.compareTo(other.name)
                if (n != 0) return n
                return proto.compareTo(other.proto)
            }
        }

        private fun shortyChar(typeDesc: String): Char = when (typeDesc[0]) {
            'L', '[' -> 'L'
            else -> typeDesc[0]
        }

        private fun align4(v: Int): Int = (v + 3) and 3.inv()

        private fun writeU16(out: ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        private fun writeU32(out: ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }

        private fun writeUleb128(out: ByteArrayOutputStream, value: Int) {
            var v = value
            do {
                var b = v and 0x7F
                v = v ushr 7
                if (v != 0) b = b or 0x80
                out.write(b)
            } while (v != 0)
        }
    }
}
