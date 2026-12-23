package android.database

/**
 * JVM unit tests only. Replaces the android.jar stub, whose constructors drop the message: Room's @Upsert tells a
 * unique-constraint conflict (then updates) from other errors by the exception message, so with the stub every
 * upsert of an existing row would fail in [dev.thecodepapaya.cardmaxxing.data.TestDatabase]. On a device the real class is used.
 */
open class SQLException : RuntimeException {
    constructor() : super()
    constructor(error: String?) : super(error)
    constructor(error: String?, cause: Throwable?) : super(error, cause)
}
