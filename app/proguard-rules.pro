# ez-vcard uses reflection for its scribe registry; keep its classes.
-keep class ezvcard.** { *; }
-dontwarn ezvcard.**

# ez-vcard has optional jsoup/freemarker deps we don't use; silence warnings.
-dontwarn org.jsoup.**
-dontwarn freemarker.**

# Room-generated classes are handled by the Room plugin; nothing extra needed.
