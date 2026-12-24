package com.lerchenflo.schneaggchatv3server.cardai

import java.io.File
import java.util.Locale
import kotlin.random.Random

/**
 * Lets a card game learn by playing against itself, by hand:
 *   ./gradlew cardTrain -Pgame=jass|tarock -Pminutes=10 [-Pnets=file] [-Pstart=new|goon|grow] [-Psize=192,384,128,96] [-Pthreads=6] [-Prest=0.35]
 * "goon": the nets of the file learn on. "grow": they get as big as "size" first. "size": the suit layer and the ones after it,
 * for the nets that play cards. "rest": part of the time nothing is calculated, so the computer stays cool.
 */
fun main(args: Array<String>) {
    Locale.setDefault(Locale.ROOT)
    val (game, minutes, path, start, size) = args
    train(when (game) { "jass" -> JassLearning; "tarock" -> TarockLearning; else -> error("No training for $game") }, minutes.toDouble(), File(path), start, size.split(",").map(String::toInt), threads = args[5].toInt(), rest = args[6].toDouble())
}

private fun <S, M> train(game: LearnableGame<S, M>, minutes: Double, file: File, start: String, size: List<Int>, threads: Int, rest: Double) {
    val nets = when (start) {
        "goon" -> loadNets(game, file)
        "grow" -> loadNets(game, file).mapIndexed { index, net -> if (index !in game.bigKinds) net else net.grownTo(size.first(), size.drop(1), Random(index)) }
        else -> game.shapes.mapIndexed { index, shape -> newCardNet(if (index !in game.bigKinds) shape else shape.sized(size.first(), size.drop(1)), Random(index)) }
    }
    println(nets.joinToString(prefix = "Nets: ") { "${it.kilobytes} KB" })
    val trainer = CardTrainer(game, threads, nets, triesPerRound = 0.0, trustInEnd = 0.5f, rest = rest)
    val startedAt = System.nanoTime()
    var next = 0L
    var missed = 0.0
    var count = 0
    file.absoluteFile.parentFile.mkdirs()
    var rounds = 0
    trainer.train(minutes, firstRate = if (start == "new") 0.001 else 0.0004, isNew = start == "new") { progress ->
        missed += progress.missed
        count++
        rounds = progress.rounds
        if (System.nanoTime() > next) {
            println("%4.1f min: %,d rounds, error %.4f".format((System.nanoTime() - startedAt) / 6e10, progress.rounds, missed / count))
            next = System.nanoTime() + 60_000_000_000
            missed = 0.0
            count = 0
            nets.save(file)
        }
    }
    nets.save(file)
    println("Saved to $file after %,d rounds, error at the end %.4f".format(rounds, missed / count))
}
