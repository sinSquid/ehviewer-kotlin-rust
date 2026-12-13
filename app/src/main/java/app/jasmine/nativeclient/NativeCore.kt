package app.jasmine.nativeclient

internal object NativeCore {
    init {
        System.loadLibrary("jasmine_core")
    }

    external fun interfaceVersion(): Int

    external fun request(payload: String): String?
}
