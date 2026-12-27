package io.jenkins.plugins.dockerbuild;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.cloud.tools.jib.image.json.ManifestTemplate;
import com.google.cloud.tools.jib.json.JsonTemplateMapper;
import java.io.IOException;

/** The list of layers of an image. Keeps the format of the base image, Docker or OCI. */
class ImageManifest implements ManifestTemplate {
    private static final String OCI = "application/vnd.oci.image.";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ObjectNode json;

    private ImageManifest(ObjectNode json) {
        this.json = json;
    }

    static ImageManifest copyOf(ManifestTemplate template) throws IOException {
        ObjectNode json = (ObjectNode) MAPPER.readTree(JsonTemplateMapper.toByteArray(template));
        json.put("mediaType", template.getManifestMediaType());
        return new ImageManifest(json);
    }

    @JsonValue
    ObjectNode getJson() {
        return json;
    }

    @Override
    @JsonIgnore
    public int getSchemaVersion() {
        return 2;
    }

    @Override
    @JsonIgnore
    public String getManifestMediaType() {
        return json.path("mediaType").asText();
    }

    JsonNode config() {
        return json.path("config");
    }

    JsonNode layers() {
        return json.path("layers");
    }

    void setConfig(String digest, long size) {
        ObjectNode config = json.withObjectProperty("config");
        config.put("digest", digest);
        config.put("size", size);
    }

    void addLayer(LayerFile layer, long size) {
        json.withArrayProperty("layers")
                .addObject()
                .put(
                        "mediaType",
                        getManifestMediaType().startsWith(OCI)
                                ? OCI + "layer.v1.tar+gzip"
                                : "application/vnd.docker.image.rootfs.diff.tar.gzip")
                .put("size", size)
                .put("digest", layer.digest());
    }

    long totalSize() {
        long size = 0;
        for (JsonNode layer : layers()) {
            size += layer.path("size").asLong();
        }
        return size;
    }

    byte[] toBytes() throws IOException {
        return JsonTemplateMapper.toByteArray(this);
    }
}
