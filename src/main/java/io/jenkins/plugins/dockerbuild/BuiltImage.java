package io.jenkins.plugins.dockerbuild;

import hudson.Util;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/** What was built. Saved with the build. */
@Restricted(NoExternalUse.class)
public class BuiltImage implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String repository;
    private final String digest;
    private final ArrayList<String> tags;
    private final String base;
    private final String baseDigest;
    private final String consoleUrl;
    private final long built;
    private Long baseCreated;
    private long size;
    private long addedSize;
    private int uploadedLayers;
    private int layers;
    private long millis;

    BuiltImage(BuildRequest request, String digest, String baseDigest) {
        this(
                request.target(),
                request.tags(),
                request.created(),
                digest,
                request.base().toString(),
                baseDigest);
    }

    BuiltImage(ImageName target, List<String> tags, Instant built, String digest, String base, String baseDigest) {
        repository = target.registry() + "/" + target.repository();
        this.digest = digest;
        this.tags = new ArrayList<>(tags);
        this.base = base;
        this.baseDigest = baseDigest;
        this.built = built.toEpochMilli();
        consoleUrl = EcrHost.parse(target.registry())
                .map(host -> host.consoleUrl(target.repository()))
                .orElse(null);
    }

    void setBaseCreated(Instant created) {
        baseCreated = created == null ? null : created.toEpochMilli();
    }

    void setSizes(long total, long added) {
        size = total;
        addedSize = added;
    }

    void setLayers(int total, int uploaded) {
        layers = total;
        uploadedLayers = uploaded;
    }

    void setMillis(long millis) {
        this.millis = millis;
    }

    /** Exactly this image, whatever happens to the tags. */
    public String getRef() {
        return repository + "@" + digest;
    }

    public String getName() {
        return nameWith(tags.get(0));
    }

    private String nameWith(String tag) {
        return repository + ":" + tag;
    }

    /** Tag to full name, so that a pipeline can write {@code image.names.latest}. */
    private Map<String, String> names() {
        Map<String, String> names = new LinkedHashMap<>();
        tags.forEach(tag -> names.put(tag, nameWith(tag)));
        return names;
    }

    /** Without the registry. */
    public String getShortName() {
        return withoutRegistry(getName());
    }

    public String getShortBase() {
        return withoutRegistry(base);
    }

    private static String withoutRegistry(String name) {
        return name.substring(name.indexOf('/') + 1);
    }

    public List<String> getTags() {
        return tags;
    }

    public String getDigest() {
        return digest;
    }

    public String getBase() {
        return base;
    }

    public String getBaseDigest() {
        return baseDigest;
    }

    /** Age of the base image at the time of the build, {@code null} if unknown. */
    public String getBaseAge() {
        // images that are built reproducibly claim to be from 1970 or 1980
        if (baseCreated == null
                || baseCreated < Instant.parse("2000-01-01T00:00:00Z").toEpochMilli()) {
            return null;
        }
        long age = Math.max(0, built - baseCreated);
        long days = Duration.ofMillis(age).toDays();
        return days == 0 ? "less than a day old" : days + (days == 1 ? " day old" : " days old");
    }

    public String getConsoleUrl() {
        return consoleUrl;
    }

    public String getTotalSize() {
        return format(size);
    }

    public String getAddedSize() {
        return format(addedSize);
    }

    public int getLayers() {
        return layers;
    }

    public int getUploadedLayers() {
        return uploadedLayers;
    }

    public String getDuration() {
        return Util.getTimeSpanString(millis);
    }

    static String format(long bytes) {
        if (bytes < 1000) {
            return bytes + " B";
        }
        return bytes < 1_000_000
                ? String.format(Locale.ROOT, "%.1f kB", bytes / 1e3)
                : String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    /** The return value of the step. */
    Map<String, Object> toMap() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ref", getRef());
        result.put("name", getName());
        result.put("names", names());
        result.put("repository", repository);
        result.put("tags", new ArrayList<>(tags));
        result.put("digest", digest);
        result.put("base", base);
        result.put("baseDigest", baseDigest);
        return result;
    }
}
