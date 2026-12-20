# These factories are also referenced directly. Keep the public entry points in case
# R8 only sees them through Media3's reflective lookup.
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory {
    public <init>(...);
    public *** set*(...);
    public *** createMediaSource(...);
}
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory {
    public <init>(...);
    public *** set*(...);
    public *** createMediaSource(...);
}
-keep class androidx.media3.exoplayer.rtsp.RtspMediaSource$Factory {
    public <init>();
    public *** set*(...);
    public *** createMediaSource(...);
}

-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.**
