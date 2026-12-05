package io.github.markusaugust.streamlord.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.Property

/** What `streamlord { }` sets in a build file. */
public interface StreamlordExtension {
    /** Whether each value written into HTML without its mark fails the build too. False unless it is set. */
    public val strict: Property<Boolean>

    /** The prefix of Datastar's attributes, `data-` unless it is set. */
    public val prefix: Property<String>

    /** The most heap the check may take, `512m` unless it is set. */
    public val maxHeapSize: Property<String>

    /** The jars of the program that checks. Unless `setFrom` sets it, it is the `streamlord-check` of the plugin's own version, from the project's repositories. */
    public val program: ConfigurableFileCollection
}
