package io.maga.hyperos.interconnect

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * Bounded, zero-hardcoding DEX scanner for locating obfuscated MiShare TapShare checks,
 * Mirror risk-status handlers, and client IMiDeviceStatusCallback implementations.
 *
 * Uses DEX string-table pre-filtering so DEX files without target anchor strings are skipped
 * immediately without decoding any class or method bytecode.
 */
internal object InterconnectDexScanner {
    data class MethodTarget(
        val className: String,
        val methodName: String,
        val descriptor: String,
    )

    data class MiShareScanResult(
        val tapShareMethods: List<MethodTarget>,
    )

    data class MirrorRiskScanResult(
        val checkStatusMethods: List<MethodTarget>,
        val callbackOnResultMethods: List<MethodTarget>,
    )

    private const val ACC_STATIC = 0x0008
    private const val ACC_ABSTRACT = 0x0400
    private const val ACC_INTERFACE = 0x0200
    private const val DEX_HEADER_SIZE = 0x70
    private const val DEX_ENDIAN_CONSTANT = 0x12345678
    private const val MAX_DEX_BYTES = 48 * 1024 * 1024
    private const val NO_INDEX = -1

    private const val DESC_TRUST_CALLBACK = "Lcom/xiaomi/trustservice/IMiDeviceStatusCallback;"
    private const val DESC_ON_RESULT = "(Ljava/lang/String;ILjava/lang/String;)V"
    private const val DESC_MIRROR_CHECK_STATUS =
        "(Ljava/lang/String;Ljava/lang/Runnable;Ljava/lang/String;ILjava/lang/String;)V"
    private const val DESC_STATIC_BOOL = "()Z"

    private const val STR_TAP_DEVICE_TAG = "TapShareSupportDeviceUtil"
    private const val STR_TAP_DEVICE_LOG = "internation rom, check device support white list!"
    private const val STR_REGION_TAG = "RegionUtil"
    private const val STR_REGION_LOG = "is region support tap share: "

    private const val STR_MIRROR_RESULT = "checkRemoteDeviceStatus result "
    private const val STR_MIRROR_DANGEROUS = "dangerous device "

    private val DEX_ENTRY_REGEX = Regex("""^classes(\d*)\.dex$""")

    private val miShareCache = ConcurrentHashMap<String, MiShareScanResult>()
    private val mirrorCache = ConcurrentHashMap<String, MirrorRiskScanResult>()
    private val callbackCache = ConcurrentHashMap<String, List<MethodTarget>>()

    internal class DexSlice(val data: ByteArray, val offset: Int, val length: Int)

    fun scanMiShareApk(apkPath: String): MiShareScanResult {
        val file = File(apkPath)
        val cacheKey = cacheKeyFor(file)
        miShareCache[cacheKey]?.let { return it }
        val result = runCatching {
            val slices = loadDexSlices(file)
            scanMiShareDexBuffers(slices)
        }.getOrElse { MiShareScanResult(emptyList()) }
        miShareCache[cacheKey] = result
        return result
    }

    fun scanMirrorRiskApk(apkPath: String): MirrorRiskScanResult {
        val file = File(apkPath)
        val cacheKey = cacheKeyFor(file)
        mirrorCache[cacheKey]?.let { return it }
        val result = runCatching {
            val slices = loadDexSlices(file)
            scanMirrorRiskDexBuffers(slices)
        }.getOrElse { MirrorRiskScanResult(emptyList(), emptyList()) }
        mirrorCache[cacheKey] = result
        return result
    }

    fun scanDeviceStatusCallbacksApk(apkPath: String): List<MethodTarget> {
        val file = File(apkPath)
        val cacheKey = cacheKeyFor(file)
        callbackCache[cacheKey]?.let { return it }
        val result = runCatching {
            val slices = loadDexSlices(file)
            scanDeviceStatusCallbacksDexBuffers(slices)
        }.getOrElse { emptyList() }
        callbackCache[cacheKey] = result
        return result
    }

    internal fun scanMiShareDexBuffers(slices: List<DexSlice>): MiShareScanResult {
        val found = LinkedHashSet<MethodTarget>()
        for (slice in slices) {
            val dex = DexFile.parse(slice) ?: continue
            val tapLogIdx = dex.findStringIndex(STR_TAP_DEVICE_LOG)
            val regionLogIdx = dex.findStringIndex(STR_REGION_LOG)
            if (tapLogIdx < 0 && regionLogIdx < 0) continue

            val tapTagIdx = if (tapLogIdx >= 0) dex.findStringIndex(STR_TAP_DEVICE_TAG) else -1
            val regionTagIdx = if (regionLogIdx >= 0) dex.findStringIndex(STR_REGION_TAG) else -1

            val exactTap = ArrayList<MethodTarget>()
            val fallbackTap = ArrayList<MethodTarget>()
            val exactRegion = ArrayList<MethodTarget>()
            val fallbackRegion = ArrayList<MethodTarget>()

            val needles = IntArray(4).apply {
                this[0] = tapLogIdx
                this[1] = tapTagIdx
                this[2] = regionLogIdx
                this[3] = regionTagIdx
            }

            for (classIdx in 0 until dex.classDefsSize) {
                val cls = dex.parseClassMethods(classIdx) ?: continue
                val boolMethods = cls.methods.filter { it.isStatic && it.descriptor == DESC_STATIC_BOOL }
                if (boolMethods.isEmpty()) continue

                var classHasTapTag: Boolean? = null
                var classHasRegionTag: Boolean? = null

                for (method in boolMethods) {
                    val refs = dex.collectMatchingStringRefs(method.codeOff, needles)
                    if (tapLogIdx >= 0 && refs.has(0)) {
                        val target = MethodTarget(descriptorToClassName(cls.descriptor), method.name, method.descriptor)
                        val tagMatch = refs.has(1) ||
                            cls.descriptor.contains(STR_TAP_DEVICE_TAG) ||
                            (tapTagIdx >= 0 && (classHasTapTag ?: dex.classReferencesString(cls, tapTagIdx).also {
                                classHasTapTag = it
                            }))
                        if (tagMatch) exactTap += target else fallbackTap += target
                    }
                    if (regionLogIdx >= 0 && refs.has(2)) {
                        val target = MethodTarget(descriptorToClassName(cls.descriptor), method.name, method.descriptor)
                        val tagMatch = refs.has(3) ||
                            cls.descriptor.contains(STR_REGION_TAG) ||
                            (regionTagIdx >= 0 && (classHasRegionTag ?: dex.classReferencesString(cls, regionTagIdx).also {
                                classHasRegionTag = it
                            }))
                        if (tagMatch) exactRegion += target else fallbackRegion += target
                    }
                }
            }

            if (exactTap.isNotEmpty()) {
                found.addAll(exactTap)
            } else if (fallbackTap.size == 1) {
                found.addAll(fallbackTap)
            }
            if (exactRegion.isNotEmpty()) {
                found.addAll(exactRegion)
            } else if (fallbackRegion.size == 1) {
                found.addAll(fallbackRegion)
            }
        }
        return MiShareScanResult(found.toList())
    }

    internal fun scanMirrorRiskDexBuffers(slices: List<DexSlice>): MirrorRiskScanResult {
        val checkMethods = LinkedHashSet<MethodTarget>()
        for (slice in slices) {
            val dex = DexFile.parse(slice) ?: continue
            val resultIdx = dex.findStringIndex(STR_MIRROR_RESULT)
            val dangerousIdx = dex.findStringIndex(STR_MIRROR_DANGEROUS)
            if (resultIdx < 0 || dangerousIdx < 0) continue

            val needles = intArrayOf(resultIdx, dangerousIdx)
            for (classIdx in 0 until dex.classDefsSize) {
                val cls = dex.parseClassMethods(classIdx) ?: continue
                for (method in cls.methods) {
                    if (!method.isStatic || method.descriptor != DESC_MIRROR_CHECK_STATUS) continue
                    val refs = dex.collectMatchingStringRefs(method.codeOff, needles)
                    if (refs.has(0) && refs.has(1)) {
                        checkMethods += MethodTarget(
                            descriptorToClassName(cls.descriptor),
                            method.name,
                            method.descriptor,
                        )
                    }
                }
            }
        }
        val callbacks = scanDeviceStatusCallbacksDexBuffers(slices)
        return MirrorRiskScanResult(checkMethods.toList(), callbacks)
    }

    internal fun scanDeviceStatusCallbacksDexBuffers(slices: List<DexSlice>): List<MethodTarget> {
        val targets = LinkedHashSet<MethodTarget>()
        val superMap = HashMap<String, String>()
        val ifaceMap = HashMap<String, List<String>>()
        val candidates = ArrayList<Pair<String, MethodTarget>>()

        for (slice in slices) {
            val dex = DexFile.parse(slice) ?: continue
            val cbDescIdx = dex.findStringIndex(DESC_TRUST_CALLBACK)
            if (cbDescIdx < 0) continue

            for (classIdx in 0 until dex.classDefsSize) {
                val cls = dex.parseClassMethods(classIdx) ?: continue
                cls.superclass?.let { superMap[cls.descriptor] = it }
                if (cls.interfaces.isNotEmpty()) {
                    ifaceMap[cls.descriptor] = cls.interfaces
                }
                if ((cls.accessFlags and (ACC_ABSTRACT or ACC_INTERFACE)) != 0) continue
                for (method in cls.methods) {
                    if (!method.isStatic && method.name == "onResult" && method.descriptor == DESC_ON_RESULT &&
                        method.codeOff > 0
                    ) {
                        candidates += cls.descriptor to MethodTarget(
                            descriptorToClassName(cls.descriptor),
                            method.name,
                            method.descriptor,
                        )
                    }
                }
            }
        }

        fun implementsTrustCallback(desc: String): Boolean {
            var cur: String? = desc
            var depth = 0
            while (cur != null && depth < 6) {
                if (cur == DESC_TRUST_CALLBACK) return true
                val ifaces = ifaceMap[cur]
                if (ifaces != null && DESC_TRUST_CALLBACK in ifaces) return true
                cur = superMap[cur]
                depth++
            }
            return false
        }

        for ((clsDesc, target) in candidates) {
            if (implementsTrustCallback(clsDesc)) {
                targets += target
            }
        }
        return targets.toList()
    }

    private fun cacheKeyFor(file: File): String =
        "${file.absolutePath}:${file.lastModified()}:${file.length()}"

    private fun loadDexSlices(apkFile: File): List<DexSlice> {
        val out = ArrayList<DexSlice>()
        if (apkFile.isFile) {
            runCatching { readApkDexEntries(apkFile, out) }
        }
        if (out.isEmpty()) {
            for (vdex in findVdexFilesForApk(apkFile)) {
                if (vdex.length() > MAX_DEX_BYTES) continue
                val bytes = runCatching { vdex.readBytes() }.getOrNull() ?: continue
                out += extractDexSlicesFromVdex(bytes)
            }
        }
        return out
    }

    private fun readApkDexEntries(apkFile: File, out: MutableList<DexSlice>) {
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries().asSequence()
                .mapNotNull { entry ->
                    val match = DEX_ENTRY_REGEX.matchEntire(entry.name) ?: return@mapNotNull null
                    val index = match.groupValues[1].toIntOrNull() ?: 1
                    index to entry
                }
                .sortedBy { it.first }
                .map { it.second }
                .toList()
            for (entry in entries) {
                if (entry.size > MAX_DEX_BYTES) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                if (bytes.size >= DEX_HEADER_SIZE && isValidDexMagic(bytes, 0)) {
                    out += DexSlice(bytes, 0, bytes.size)
                }
            }
        }
    }

    private fun findVdexFilesForApk(apkFile: File): List<File> {
        val parent = apkFile.absoluteFile.parentFile ?: return emptyList()
        val oatDir = File(parent, "oat")
        if (!oatDir.isDirectory) return emptyList()
        val baseName = apkFile.nameWithoutExtension
        val preferred = ArrayList<File>()
        val others = ArrayList<File>()
        val archDirs = oatDir.listFiles { f -> f.isDirectory }?.sortedBy { it.name }.orEmpty()
        for (archDir in archDirs) {
            val vdexFiles = archDir.listFiles { f -> f.isFile && f.name.endsWith(".vdex", ignoreCase = true) }
                ?.sortedBy { it.name }.orEmpty()
            for (file in vdexFiles) {
                if (file.nameWithoutExtension == baseName) preferred += file else others += file
            }
        }
        return if (preferred.isNotEmpty()) preferred else others
    }

    private fun extractDexSlicesFromVdex(vdexBytes: ByteArray): List<DexSlice> {
        val result = ArrayList<DexSlice>()
        val limit = vdexBytes.size - DEX_HEADER_SIZE
        var pos = 0
        while (pos <= limit) {
            if (isValidDexMagic(vdexBytes, pos)) {
                val fileSize = readU32(vdexBytes, pos + 0x20)
                val headerSize = readU32(vdexBytes, pos + 0x24)
                val endianTag = readU32(vdexBytes, pos + 0x28)
                val endLong = pos.toLong() + (fileSize.toLong() and 0xFFFFFFFFL)
                if (headerSize == DEX_HEADER_SIZE &&
                    endianTag == DEX_ENDIAN_CONSTANT &&
                    fileSize >= DEX_HEADER_SIZE &&
                    endLong <= vdexBytes.size.toLong()
                ) {
                    result += DexSlice(vdexBytes, pos, fileSize)
                    pos += fileSize
                    continue
                }
            }
            pos++
        }
        return result
    }

    private fun descriptorToClassName(descriptor: String): String {
        val trimmed = if (descriptor.startsWith('L') && descriptor.endsWith(';')) {
            descriptor.substring(1, descriptor.length - 1)
        } else descriptor
        return trimmed.replace('/', '.')
    }

    private class BitMask(private val bits: Int) {
        fun has(index: Int): Boolean = (bits and (1 shl index)) != 0
    }

    private data class MethodHeader(
        val name: String,
        val descriptor: String,
        val accessFlags: Int,
        val codeOff: Int,
    ) {
        val isStatic: Boolean get() = (accessFlags and ACC_STATIC) != 0
    }

    private data class ParsedClass(
        val descriptor: String,
        val accessFlags: Int,
        val superclass: String?,
        val interfaces: List<String>,
        val methods: List<MethodHeader>,
    )

    private class DexFile(
        private val data: ByteArray,
        private val base: Int,
        private val fileSize: Int,
        private val stringIdsSize: Int,
        private val stringIdsOff: Int,
        private val typeIdsSize: Int,
        private val typeIdsOff: Int,
        private val protoIdsSize: Int,
        private val protoIdsOff: Int,
        private val methodIdsSize: Int,
        private val methodIdsOff: Int,
        val classDefsSize: Int,
        private val classDefsOff: Int,
    ) {
        private val stringCache = HashMap<Int, String>()
        private val protoCache = HashMap<Int, String>()

        /**
         * Binary search over sorted DEX `string_ids` table: O(log N) lookup with near-zero allocation.
         */
        fun findStringIndex(needle: String): Int {
            var lo = 0
            var hi = stringIdsSize - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cmp = compareStringAt(mid, needle)
                when {
                    cmp == 0 -> return mid
                    cmp < 0 -> lo = mid + 1
                    else -> hi = mid - 1
                }
            }
            return -1
        }

        private fun compareStringAt(stringIdx: Int, needle: String): Int {
            val s = string(stringIdx)
            return s.compareTo(needle)
        }

        fun parseClassMethods(classIdx: Int): ParsedClass? {
            if (classIdx < 0 || classIdx >= classDefsSize) return null
            val defOff = classDefsOff + classIdx * 32
            if (defOff + 32 > fileSize) return null
            val clsTypeIdx = u32(defOff)
            val descriptor = type(clsTypeIdx) ?: return null
            val accessFlags = u32(defOff + 4)
            val superIdx = u32(defOff + 8)
            val superclass = if (superIdx == NO_INDEX) null else type(superIdx)
            val interfacesOff = u32(defOff + 12)
            val interfaces = if (interfacesOff == 0) emptyList() else readTypeList(interfacesOff)
            val classDataOff = u32(defOff + 24)
            if (classDataOff == 0 || classDataOff >= fileSize) {
                return ParsedClass(descriptor, accessFlags, superclass, interfaces, emptyList())
            }

            val c = Cursor(classDataOff)
            val staticFieldsSize = c.readUleb128()
            val instanceFieldsSize = c.readUleb128()
            val directMethodsSize = c.readUleb128()
            val virtualMethodsSize = c.readUleb128()

            for (i in 0 until staticFieldsSize) {
                c.readUleb128()
                c.readUleb128()
            }
            for (i in 0 until instanceFieldsSize) {
                c.readUleb128()
                c.readUleb128()
            }

            val methods = ArrayList<MethodHeader>(directMethodsSize + virtualMethodsSize)
            var methodIdx = 0
            for (i in 0 until directMethodsSize) {
                methodIdx += c.readUleb128()
                val access = c.readUleb128()
                val codeOff = c.readUleb128()
                val ref = methodRef(methodIdx)
                if (ref != null) {
                    methods += MethodHeader(ref.name, ref.descriptor, access, codeOff)
                }
            }
            methodIdx = 0
            for (i in 0 until virtualMethodsSize) {
                methodIdx += c.readUleb128()
                val access = c.readUleb128()
                val codeOff = c.readUleb128()
                val ref = methodRef(methodIdx)
                if (ref != null) {
                    methods += MethodHeader(ref.name, ref.descriptor, access, codeOff)
                }
            }
            return ParsedClass(descriptor, accessFlags, superclass, interfaces, methods)
        }

        fun classReferencesString(cls: ParsedClass, targetStrIdx: Int): Boolean {
            if (targetStrIdx < 0) return false
            val single = intArrayOf(targetStrIdx)
            for (method in cls.methods) {
                if (collectMatchingStringRefs(method.codeOff, single).has(0)) {
                    return true
                }
            }
            return false
        }

        fun collectMatchingStringRefs(codeOff: Int, targetStrIndices: IntArray): BitMask {
            if (codeOff <= 0 || codeOff + 16 > fileSize) return BitMask(0)
            val insnsSize = u32(codeOff + 12)
            val insnsOff = codeOff + 16
            if (insnsSize <= 0 || insnsOff.toLong() + insnsSize.toLong() * 2L > fileSize.toLong()) {
                return BitMask(0)
            }

            var mask = 0
            var pc = 0
            while (pc < insnsSize) {
                val word0 = codeUnit(insnsOff, pc)
                val opcode = word0 and 0xFF
                val width = instructionWidth(insnsOff, pc, word0, opcode, insnsSize)
                if (width <= 0 || pc + width > insnsSize) break

                if (opcode == 0x1a) { // const-string vAA, string@BBBB
                    val strIdx = codeUnit(insnsOff, pc + 1)
                    for (i in targetStrIndices.indices) {
                        if (targetStrIndices[i] == strIdx) mask = mask or (1 shl i)
                    }
                } else if (opcode == 0x1b) { // const-string/jumbo vAA, string@BBBBBBBB
                    val strIdx = codeUnit(insnsOff, pc + 1) or (codeUnit(insnsOff, pc + 2) shl 16)
                    for (i in targetStrIndices.indices) {
                        if (targetStrIndices[i] == strIdx) mask = mask or (1 shl i)
                    }
                }
                pc += width
            }
            return BitMask(mask)
        }

        private fun instructionWidth(insnsOff: Int, pc: Int, word0: Int, opcode: Int, insnsSize: Int): Int {
            if (opcode == 0x00) {
                return when (word0) {
                    0x0000 -> 1
                    0x0100 -> {
                        if (pc + 1 >= insnsSize) return insnsSize - pc
                        4 + codeUnit(insnsOff, pc + 1) * 2
                    }
                    0x0200 -> {
                        if (pc + 1 >= insnsSize) return insnsSize - pc
                        2 + codeUnit(insnsOff, pc + 1) * 4
                    }
                    0x0300 -> {
                        if (pc + 3 >= insnsSize) return insnsSize - pc
                        val elemWidth = codeUnit(insnsOff, pc + 1).toLong()
                        val elemCount = (codeUnit(insnsOff, pc + 2).toLong() and 0xFFFFL) or
                            ((codeUnit(insnsOff, pc + 3).toLong() and 0xFFFFL) shl 16)
                        val units = 4L + ((elemCount * elemWidth + 1L) ushr 1)
                        units.coerceAtMost((insnsSize - pc).toLong()).toInt()
                    }
                    else -> 1
                }
            }
            return OPCODE_WIDTHS[opcode].toInt()
        }

        private fun codeUnit(insnsOff: Int, pc: Int): Int {
            val abs = base + insnsOff + (pc shl 1)
            return (data[abs].toInt() and 0xFF) or ((data[abs + 1].toInt() and 0xFF) shl 8)
        }

        private fun u16(relOff: Int): Int {
            val abs = base + relOff
            return (data[abs].toInt() and 0xFF) or ((data[abs + 1].toInt() and 0xFF) shl 8)
        }

        private fun u32(relOff: Int): Int = readU32(data, base + relOff)

        private fun typeDescriptorIdx(typeIdx: Int): Int? {
            if (typeIdx < 0 || typeIdx >= typeIdsSize) return null
            return u32(typeIdsOff + typeIdx * 4)
        }

        private fun stringDataOff(stringIdx: Int): Int? {
            if (stringIdx < 0 || stringIdx >= stringIdsSize) return null
            val off = u32(stringIdsOff + stringIdx * 4)
            return if (off in 1 until fileSize) off else null
        }

        private fun string(stringIdx: Int): String = stringCache.getOrPut(stringIdx) {
            val off = stringDataOff(stringIdx) ?: return@getOrPut ""
            val c = Cursor(off)
            val utf16Size = c.readUleb128()
            decodeMutf8(c, utf16Size)
        }

        private fun decodeMutf8(c: Cursor, expectedUtf16: Int): String {
            val chars = CharArray(expectedUtf16.coerceIn(0, 4096))
            var out = 0
            while (c.pos < fileSize) {
                val a = data[base + c.pos++].toInt() and 0xFF
                if (a == 0) break
                val ch: Char = when {
                    a < 0x80 -> a.toChar()
                    (a and 0xE0) == 0xC0 -> {
                        if (c.pos >= fileSize) break
                        val b = data[base + c.pos++].toInt() and 0xFF
                        (((a and 0x1F) shl 6) or (b and 0x3F)).toChar()
                    }
                    (a and 0xF0) == 0xE0 -> {
                        if (c.pos + 1 >= fileSize) break
                        val b = data[base + c.pos++].toInt() and 0xFF
                        val d = data[base + c.pos++].toInt() and 0xFF
                        (((a and 0x0F) shl 12) or ((b and 0x3F) shl 6) or (d and 0x3F)).toChar()
                    }
                    else -> '\uFFFD'
                }
                if (out < chars.size) {
                    chars[out++] = ch
                } else {
                    val sb = StringBuilder(out + 32).append(chars, 0, out).append(ch)
                    while (c.pos < fileSize) {
                        val x = data[base + c.pos++].toInt() and 0xFF
                        if (x == 0) break
                        when {
                            x < 0x80 -> sb.append(x.toChar())
                            (x and 0xE0) == 0xC0 && c.pos < fileSize -> {
                                val y = data[base + c.pos++].toInt() and 0xFF
                                sb.append((((x and 0x1F) shl 6) or (y and 0x3F)).toChar())
                            }
                            (x and 0xF0) == 0xE0 && c.pos + 1 < fileSize -> {
                                val y = data[base + c.pos++].toInt() and 0xFF
                                val z = data[base + c.pos++].toInt() and 0xFF
                                sb.append((((x and 0x0F) shl 12) or ((y and 0x3F) shl 6) or (z and 0x3F)).toChar())
                            }
                            else -> sb.append('\uFFFD')
                        }
                    }
                    return sb.toString()
                }
            }
            return String(chars, 0, out)
        }

        private fun type(typeIdx: Int): String? {
            val descIdx = typeDescriptorIdx(typeIdx) ?: return null
            return string(descIdx)
        }

        private fun readTypeList(relOff: Int): List<String> {
            if (relOff <= 0 || relOff + 4 > fileSize) return emptyList()
            val count = u32(relOff)
            if (count <= 0 || relOff.toLong() + 4L + count.toLong() * 2L > fileSize.toLong()) return emptyList()
            val out = ArrayList<String>(count)
            for (i in 0 until count) {
                type(u16(relOff + 4 + i * 2))?.let { out += it }
            }
            return out
        }

        private fun protoDescriptor(protoIdx: Int): String = protoCache.getOrPut(protoIdx) {
            if (protoIdx < 0 || protoIdx >= protoIdsSize) return@getOrPut ""
            val off = protoIdsOff + protoIdx * 12
            val retType = type(u32(off + 4)) ?: ""
            val paramsOff = u32(off + 8)
            if (paramsOff == 0) {
                "()$retType"
            } else {
                val params = readTypeList(paramsOff)
                buildString {
                    append('(')
                    for (p in params) append(p)
                    append(')')
                    append(retType)
                }
            }
        }

        private data class MethodRef(val owner: String, val descriptor: String, val name: String)

        private fun methodRef(methodIdx: Int): MethodRef? {
            if (methodIdx < 0 || methodIdx >= methodIdsSize) return null
            val off = methodIdsOff + methodIdx * 8
            val owner = type(u16(off)) ?: return null
            val desc = protoDescriptor(u16(off + 2))
            val name = string(u32(off + 4))
            return MethodRef(owner, desc, name)
        }

        private inner class Cursor(var pos: Int) {
            fun readUleb128(): Int {
                var result = 0
                var shift = 0
                while (pos < fileSize && shift <= 28) {
                    val b = data[base + pos++].toInt() and 0xFF
                    result = result or ((b and 0x7F) shl shift)
                    if ((b and 0x80) == 0) break
                    shift += 7
                }
                return result
            }
        }

        companion object {
            fun parse(slice: DexSlice): DexFile? {
                val data = slice.data
                val base = slice.offset
                val len = slice.length
                if (base < 0 || len < DEX_HEADER_SIZE || base + len > data.size) return null
                if (!isValidDexMagic(data, base)) return null
                val fileSize = readU32(data, base + 0x20)
                val headerSize = readU32(data, base + 0x24)
                val endianTag = readU32(data, base + 0x28)
                if (headerSize != DEX_HEADER_SIZE || endianTag != DEX_ENDIAN_CONSTANT) return null
                if (fileSize < DEX_HEADER_SIZE || fileSize > len) return null
                return DexFile(
                    data = data,
                    base = base,
                    fileSize = fileSize,
                    stringIdsSize = readU32(data, base + 0x38),
                    stringIdsOff = readU32(data, base + 0x3C),
                    typeIdsSize = readU32(data, base + 0x40),
                    typeIdsOff = readU32(data, base + 0x44),
                    protoIdsSize = readU32(data, base + 0x48),
                    protoIdsOff = readU32(data, base + 0x4C),
                    methodIdsSize = readU32(data, base + 0x58),
                    methodIdsOff = readU32(data, base + 0x5C),
                    classDefsSize = readU32(data, base + 0x60),
                    classDefsOff = readU32(data, base + 0x64),
                )
            }
        }
    }

    private fun isValidDexMagic(bytes: ByteArray, off: Int): Boolean {
        if (off < 0 || off + 8 > bytes.size) return false
        return bytes[off] == 'd'.code.toByte() &&
            bytes[off + 1] == 'e'.code.toByte() &&
            bytes[off + 2] == 'x'.code.toByte() &&
            bytes[off + 3] == '\n'.code.toByte() &&
            bytes[off + 4] == '0'.code.toByte() &&
            bytes[off + 5] in '3'.code.toByte()..'4'.code.toByte() &&
            bytes[off + 6] in '0'.code.toByte()..'9'.code.toByte() &&
            bytes[off + 7] == 0.toByte()
    }

    private fun readU32(bytes: ByteArray, off: Int): Int =
        (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)

    private val OPCODE_WIDTHS = byteArrayOf(
        1, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 1, 1, 1, 1, 1,
        1, 1, 1, 2, 3, 2, 2, 3, 5, 2, 2, 3, 2, 1, 1, 2,
        2, 1, 2, 2, 3, 3, 3, 1, 1, 2, 3, 3, 3, 2, 2, 2,
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1,
        1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 3,
        3, 3, 3, 1, 3, 3, 3, 3, 3, 1, 1, 1, 1, 1, 1, 1,
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 4, 4, 3, 3, 2, 2,
    )
}
