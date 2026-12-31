package net.ryuya_dev.homepodbridge.halprobe

/** r_submix モジュールが公開するミックスポートを入出力の向きで特定する。 */
internal data class MixPortIds(val output: Int, val input: Int) {
    enum class Direction {
        INPUT,
        OUTPUT,
    }

    companion object {
        fun read(state: ReadOnlyHalState): MixPortIds {
            val ports = state.objects(11, "android.media.audio.common.AudioPort")!!
            return resolve(
                ports.mapNotNull { port ->
                    val direction = direction(port!!) ?: return@mapNotNull null
                    ReadOnlyHalState.integer(port, "id") to direction
                },
            )
        }

        fun direction(port: Any): Direction? {
            val ext = ReadOnlyHalState.field(port, "ext")!!
            if (!ReadOnlyHalState.tag(ext, "mix")) return null
            val flags = ReadOnlyHalState.field(port, "flags")!!
            return when {
                ReadOnlyHalState.tag(flags, "input") -> Direction.INPUT
                ReadOnlyHalState.tag(flags, "output") -> Direction.OUTPUT
                else -> throw SecurityException("Unknown mix direction")
            }
        }

        fun resolve(ports: List<Pair<Int, Direction>>): MixPortIds {
            val output = ports.singleOrNull { it.second == Direction.OUTPUT }?.first
            val input = ports.singleOrNull { it.second == Direction.INPUT }?.first
            if (output == null || input == null || output <= 0 || input <= 0 || output == input)
                throw SecurityException("Missing or ambiguous submix ports")
            return MixPortIds(output, input)
        }
    }
}
