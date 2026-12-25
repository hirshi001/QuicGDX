# Read by Android's code shrinker (R8) from the jar. Native code finds these by name.
-keepclasseswithmembers,includedescriptorclasses class com.hirshi001.quicgdx.ngtcp2.** {
    native <methods>;
}
-keep,includedescriptorclasses interface com.hirshi001.quicgdx.ngtcp2.ConnectionCallbacks {
    *;
}
