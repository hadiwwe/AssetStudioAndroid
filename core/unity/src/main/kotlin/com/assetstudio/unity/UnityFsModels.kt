package com.assetstudio.unity

data class UnityFsHeader(val formatVersion:Int,val playerVersion:String,val engineVersion:String,val totalSize:Long,val compressedBlocksInfoSize:Long,val uncompressedBlocksInfoSize:Long,val flags:Long) {
    val infoAtEnd:Boolean get() = flags and 0x80L != 0L
    val infoCompression:Int get() = (flags and 0x3fL).toInt()
}
data class UnityFsBlock(val uncompressedSize:Long,val compressedSize:Long,val flags:Int)
data class UnityFsNode(val offset:Long,val size:Long,val flags:Long,val path:String)
data class UnityFsBundle(val header:UnityFsHeader,val blocks:List<UnityFsBlock>,val nodes:List<UnityFsNode>,internal val source:ByteArray,internal val dataOffset:Int)
sealed interface UnityInspection {
    data class UnityFs(val bundle:UnityFsBundle):UnityInspection
    data class Apk(val entries:List<String>,val totalEntries:Int,val unityCandidates:List<String>):UnityInspection
    data class Zip(val info: ZipInspection): UnityInspection
    data class Serialized(val header: SerializedFileHeader): UnityInspection
    data class Unknown(val reason:String):UnityInspection
}
