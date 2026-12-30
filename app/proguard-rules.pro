# Project-specific ProGuard / R8 rules for nawv.

# Preserve apksig ASN.1 annotations, generic signatures, and reflectively accessed
# fields/constructors used by Asn1BerParser and Asn1DerEncoder.
-keepattributes *Annotation*,Signature,InnerClasses
-keep @interface com.android.apksig.internal.asn1.Asn1Class
-keep @interface com.android.apksig.internal.asn1.Asn1Field
-keep @com.android.apksig.internal.asn1.Asn1Class class * {
    <init>();
    @com.android.apksig.internal.asn1.Asn1Field *;
}
-keep class com.android.apksig.internal.asn1.Asn1Type { *; }
-keep class com.android.apksig.internal.asn1.Asn1Tagging { *; }
-keep class com.android.apksig.internal.asn1.Asn1TagClass { *; }
-keep class com.android.apksig.internal.asn1.Asn1OpaqueObject { *; }

