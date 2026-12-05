package app.emi.core.index

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Como ler uma imagem com OCR sem perder texto: prints normais na resolução cheia (reduzir um
 * print de 1280 px deixa letra pequena ilegível), fotos grandes reduzidas a ~6 MP, e prints
 * longos (rolagem) em faixas horizontais com sobreposição, cada uma lida em separado e juntada
 * com [SearchText.joinOcrTiles]. Reduzir um print de 1280×12000 para caber em 2048 px deixava
 * a letra com 3 px de altura.
 */
object ImageTiles {
    /** Faixa da imagem original, em pixels, de [top] até [bottom] (exclusivo), largura inteira. */
    data class Band(val top: Int, val bottom: Int)

    /**
     * [sampleSize]: potência de 2 para o decodificador (memória). [width] e [bandHeights]: tamanho
     * final que o OCR recebe. [truncated]: a imagem é mais alta que [MAX_TILES] faixas e o fim ficou de fora.
     */
    data class Plan(val bands: List<Band>, val scale: Float, val sampleSize: Int, val truncated: Boolean) {
        val tiled: Boolean get() = bands.size > 1
    }

    const val MAX_SIDE = 3200
    const val MAX_PIXELS = 6_000_000
    /** Acima disto (altura/largura) é print de rolagem: lê em faixas. Um print do Pixel é ~2,2. */
    const val TALL_RATIO = 2.8f
    const val TILE_WIDTH = 1440
    const val TILE_HEIGHT = 2400
    const val OVERLAP = 160
    const val MAX_TILES = 20

    fun plan(width: Int, height: Int): Plan {
        require(width > 0 && height > 0) { "imagem vazia" }
        if (height.toFloat() / width <= TALL_RATIO) {
            val scale = min(1f, min(MAX_SIDE.toFloat() / max(width, height), sqrt(MAX_PIXELS.toFloat() / (width.toLong() * height))))
            return Plan(listOf(Band(0, height)), scale, sample(scale), truncated = false)
        }
        val scale = min(1f, TILE_WIDTH.toFloat() / width)
        val tile = ceil(TILE_HEIGHT / scale).toInt()
        val overlap = ceil(OVERLAP / scale).toInt()
        val bands = mutableListOf<Band>()
        var top = 0
        while (bands.size < MAX_TILES) {
            val bottom = min(height, top + tile)
            // Última faixa muito curta: estica a anterior em vez de ler um retalho.
            if (bands.isNotEmpty() && bottom - top < tile / 4 && bottom == height) {
                bands[bands.lastIndex] = bands.last().copy(bottom = height)
                break
            }
            bands += Band(top, bottom)
            if (bottom == height) break
            top = bottom - overlap
        }
        return Plan(bands, scale, sample(scale), truncated = bands.last().bottom < height)
    }

    /** Maior potência de 2 que não reduz abaixo da escala pedida. */
    private fun sample(scale: Float): Int {
        var s = 1
        while (s * 2 * scale <= 1f) s *= 2
        return s
    }
}
