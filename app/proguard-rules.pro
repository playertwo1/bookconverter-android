# Keep NativeMobiBridge and its JNI native entry points bound to libmobi_jni.so
# (Java_io_github_playertwo1_bookconverter_data_NativeMobiBridge_extractMobiToDir).
-keep class io.github.playertwo1.bookconverter.data.NativeMobiBridge {
    public static final io.github.playertwo1.bookconverter.data.NativeMobiBridge INSTANCE;
    native <methods>;
}
