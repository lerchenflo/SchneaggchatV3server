package com.lerchenflo.schneaggchatv3server.games.live.drawguess

import com.lerchenflo.schneaggchatv3server.games.live.drawguess.DrawGuessFrame.Element

/** What is on the paper in one turn. Every change returns false when the limits or the [twist] don't allow it. */
class Drawing(private val twist: DrawTwist) {
    var paper = WHITE
        private set

    private val drawn = mutableListOf<Element>()
    val elements: List<Element> get() = drawn

    /** Also of elements that were undone. */
    private var highestId = 0

    /** A new element, or more points for the last one if that is a pen stroke with the same id. */
    fun draw(piece: Element): Boolean {
        val stroke = drawn.lastOrNull()?.takeIf { it.id == piece.id && it.kind == DrawKind.PEN && piece.kind == DrawKind.PEN }
        val isAllowed = isValid(piece) && hasRoomFor(piece) && if (stroke != null) hasSameLook(stroke, piece) else isNewAllowed(piece)
        if (!isAllowed) return false
        if (stroke != null) {
            drawn[drawn.lastIndex] = stroke.copy(points = stroke.points + piece.points)
        } else {
            drawn += piece
            highestId = piece.id
        }
        return true
    }

    fun undo(): Boolean {
        if (drawn.isEmpty() || twist == DrawTwist.ONE_LINE) return false
        drawn.removeLast()
        return true
    }

    fun paint(color: Int): Boolean {
        if (color !in COLORS) return false
        paper = color
        return true
    }

    fun clear(): Boolean {
        if (twist == DrawTwist.ONE_LINE) return false
        drawn.clear()
        paper = WHITE
        return true
    }

    private fun isValid(piece: Element): Boolean {
        val points = piece.points.chunked(2)
        val isShape = piece.kind != DrawKind.PEN
        return (piece.color in COLORS || piece.color == PAPER_COLOR) && piece.width in WIDTHS &&
            points.isNotEmpty() && points.all { it.size == 2 && it[0] in 0..PAPER_WIDTH && it[1] in 0..PAPER_HEIGHT } &&
            (!isShape || points.size == 2) &&
            (!piece.isFilled || piece.kind == DrawKind.RECT || piece.kind == DrawKind.OVAL)
    }

    private fun hasRoomFor(piece: Element): Boolean = drawn.sumOf { it.points.size } + piece.points.size <= MAX_POINTS * 2

    private fun hasSameLook(stroke: Element, piece: Element): Boolean =
        stroke.color == piece.color && stroke.width == piece.width

    private fun isNewAllowed(piece: Element): Boolean {
        if (piece.id <= highestId || drawn.size >= MAX_ELEMENTS) return false
        return when (twist) {
            DrawTwist.ONE_LINE -> drawn.isEmpty() && piece.kind == DrawKind.PEN
            DrawTwist.ONE_COLOR -> piece.color == PAPER_COLOR || drawn.all { it.color == PAPER_COLOR || it.color == piece.color }
            DrawTwist.NONE, DrawTwist.MIRROR, DrawTwist.FADING -> true
        }
    }

    companion object {
        const val PAPER_WIDTH = 1000
        const val PAPER_HEIGHT = 750
        const val MAX_ELEMENTS = 400
        const val MAX_POINTS = 8_000

        /** Places in the palette of the app. */
        val COLORS = 0..11
        const val WHITE = 1

        /** Only of elements: always looks like the paper, also when its color changes later, so what is erased stays erased. */
        const val PAPER_COLOR = 12
        private val WIDTHS = setOf(6, 12, 24, 48)
    }
}
