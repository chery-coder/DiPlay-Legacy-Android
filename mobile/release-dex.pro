# The D8 release merge placed MultiDex's ZipUtil in a secondary DEX after adding DiAuto.
# Use R8 for legacy main-dex placement while retaining the existing release bytecode policy.
-dontshrink
-dontoptimize
-dontobfuscate
-keepattributes *

# Conscrypt's platform socket adapters refer to hidden types on the Android versions they support.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl

# AndroidX still contains the deprecated API 23 fingerprint adapter, which DiPlay does not invoke.
-dontwarn android.hardware.fingerprint.FingerprintManager
-dontwarn android.hardware.fingerprint.FingerprintManager$AuthenticationCallback
-dontwarn android.hardware.fingerprint.FingerprintManager$AuthenticationResult
-dontwarn android.hardware.fingerprint.FingerprintManager$CryptoObject

# Bouncy Castle also contains a desktop-Java LDAP certificate store, which DiPlay does not use.
-dontwarn javax.naming.NamingEnumeration
-dontwarn javax.naming.NamingException
-dontwarn javax.naming.directory.Attribute
-dontwarn javax.naming.directory.Attributes
-dontwarn javax.naming.directory.DirContext
-dontwarn javax.naming.directory.InitialDirContext
-dontwarn javax.naming.directory.SearchControls
-dontwarn javax.naming.directory.SearchResult
