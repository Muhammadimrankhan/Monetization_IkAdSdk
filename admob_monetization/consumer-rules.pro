# Consumer ProGuard rules for apps that depend on this library.
# Add keep rules here only when the library exposes APIs that are accessed by reflection.

# MediationPrivacy reads GPP US section opt-outs through their public getters by reflection.
-keep public class com.iab.gpp.encoder.section.** { public *; }
