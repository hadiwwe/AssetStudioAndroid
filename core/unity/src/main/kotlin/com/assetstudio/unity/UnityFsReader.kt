package com.assetstudio.unity

import net.jpountz.lz4.LZ4Factory
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Initial UnityFS parser: supports no compression and LZ4/LZ4HC block data. */
object UnityFsReader {
    private const val MAX_INPUT_BYTES=536870912
    private const val MAX_BLOCK_BYTES=268435456
    fun read(input:InputStream):UnityFsBundle {
        val source=readBounded(input,MAX_INPUT_BYTES); val c=BinaryCursor(source)
        require(c.cString(32)=="UnityFS") { "Not a UnityFS bundle" }
        val version=c.i32be(); require(version in 6..8) { "Unsupported UnityFS format version: $version" }
        val player=c.cString(); val engine=c.cString(); val total=c.i64be()
        val comp=c.u32be(); val uncomp=c.u32be(); val flags=c.u32be()
        require(total in 1..source.size.toLong()) { "Invalid UnityFS total size" }
        require(comp<=MAX_BLOCK_BYTES && uncomp<=MAX_BLOCK_BYTES) { "UnityFS metadata too large" }
        val header=UnityFsHeader(version,player,engine,total,comp,uncomp,flags)
        val infoStart=if(header.infoAtEnd) (total-comp).toInt() else c.position
        require(infoStart>=c.position && infoStart.toLong()+comp<=total) { "Invalid UnityFS metadata offset" }
        val infoData=decode(source.copyOfRange(infoStart,infoStart+comp.toInt()),uncomp.toInt(),header.infoCompression)
        val info=BinaryCursor(infoData); info.skip(16)
        val blockCount=info.i32be(); require(blockCount in 0..100000) { "Invalid block count" }
        val blocks=ArrayList<UnityFsBlock>(blockCount)
        repeat(blockCount) {
            val u=info.u32be(); val z=info.u32be(); val f=info.u16be()
            require(u<=MAX_BLOCK_BYTES && z<=MAX_BLOCK_BYTES) { "UnityFS block too large" }
            blocks+=UnityFsBlock(u,z,f)
        }
        val nodeCount=info.i32be(); require(nodeCount in 0..1000000) { "Invalid node count" }
        val nodes=ArrayList<UnityFsNode>(nodeCount)
        repeat(nodeCount) {
            val offset=info.i64be(); val size=info.i64be(); val f=info.u32be(); val path=info.cString(32768)
            require(offset>=0 && size>=0) { "Invalid node range" }
            nodes+=UnityFsNode(offset,size,f,path)
        }
        val dataOffset=if(header.infoAtEnd) c.position else infoStart+comp.toInt()
        return UnityFsBundle(header,blocks,nodes,source,dataOffset)
    }
    fun extractNode(bundle:UnityFsBundle,node:UnityFsNode):ByteArray {
        val total=bundle.blocks.sumOf{it.uncompressedSize}
        require(node.offset<=total && node.size<=total-node.offset && node.size<=MAX_INPUT_BYTES) { "Node range exceeds limits" }
        val out=ByteArrayOutputStream(node.size.toInt()); var logical=0L; var compressedOffset=bundle.dataOffset
        for(block in bundle.blocks) {
            val end=logical+block.uncompressedSize
            if(node.offset<end && node.offset+node.size>logical) {
                val packedEnd=compressedOffset+block.compressedSize.toInt()
                require(compressedOffset>=0 && packedEnd<=bundle.source.size) { "Block outside bundle" }
                val decoded=decode(bundle.source.copyOfRange(compressedOffset,packedEnd),block.uncompressedSize.toInt(),block.flags and 0x3f)
                val from=maxOf(0L,node.offset-logical).toInt()
                val to=minOf(block.uncompressedSize,node.offset+node.size-logical).toInt()
                if(to>from) out.write(decoded,from,to-from)
            }
            logical=end; compressedOffset+=block.compressedSize.toInt()
        }
        require(out.size().toLong()==node.size) { "Could not reconstruct complete node" }
        return out.toByteArray()
    }
    private fun decode(input:ByteArray,size:Int,compression:Int):ByteArray {
        require(size in 0..MAX_BLOCK_BYTES) { "Decompressed data exceeds limit" }
        return when(compression) {
            0 -> { require(input.size==size) { "Uncompressed size mismatch" }; input }
            2,3 -> ByteArray(size).also { output ->
                val written=LZ4Factory.fastestInstance().safeDecompressor().decompress(input,0,input.size,output,0,output.size)
                require(written==size) { "LZ4 size mismatch" }
            }
            1 -> decodeLzma(input, size)
            else -> throw UnsupportedOperationException("Unsupported compression: $compression")
        }
    }
    private fun decodeLzma(input: ByteArray, expectedSize: Int): ByteArray {
        require(input.size >= 5) { "Truncated UnityFS LZMA block" }
        val properties = input[0]
        val dictionarySize = (input[1].toInt() and 0xff) or
            ((input[2].toInt() and 0xff) shl 8) or
            ((input[3].toInt() and 0xff) shl 16) or
            ((input[4].toInt() and 0xff) shl 24)
        require(dictionarySize in 4096..(256 * 1024 * 1024)) { "Invalid LZMA dictionary size" }
        val decoder = org.tukaani.xz.LZMAInputStream(
            java.io.ByteArrayInputStream(input, 5, input.size - 5),
            expectedSize.toLong(),
            properties,
            dictionarySize
        )
        return decoder.use { stream ->
            val output = ByteArray(expectedSize)
            var offset = 0
            while (offset < expectedSize) {
                val count = stream.read(output, offset, expectedSize - offset)
                if (count < 0) break
                if (count == 0) continue
                offset += count
            }
            require(offset == expectedSize) { "LZMA output size mismatch: expected $expectedSize, got $offset" }
            output
        }
    }

    private fun readBounded(input:InputStream,max:Int):ByteArray {
        val out=ByteArrayOutputStream(); val buf=ByteArray(65536); var total=0
        while(true) { val n=input.read(buf); if(n<0) break; total+=n; require(total<=max) { "Input exceeds memory limit" }; out.write(buf,0,n) }
        return out.toByteArray()
    }
}
