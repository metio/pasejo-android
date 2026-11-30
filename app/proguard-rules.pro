# SPDX-FileCopyrightText: The pasejo Authors
# SPDX-License-Identifier: 0BSD

# The bindings call into the native library through JNA, which reflects on
# these classes.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class wtf.metio.pasejo.core.** { *; }
-dontwarn java.awt.**
-keep class wtf.metio.pasejo.git.** { *; }

# WorkManager opens its Room database through WorkDatabase_Impl's no-argument
# constructor, found by reflection. Room 2.6's own rule keeps database classes
# without their members, and R8's full mode keeps no constructor implicitly.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
