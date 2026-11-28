package lyrics.render

/**
 * The stack again, with the fill switched off.
 *
 * Ported from `Snap` in `aligner/renderers.py`. A word does not fill in as it
 * is held -- it takes the sung colour whole at the moment it starts.
 * Everything else about the stack is inherited: the blur, the focus band, the
 * pop and the rise.
 */
class Snap(v: View) : Flow(v) {
    override val name = "snap"
    override val snap = true
}
