@file:JvmName("Util")

package fx

fun twiceFacade(a: Int): Int {
    // mutation-ignore next-line MATH : facade
    return a * 2
}
