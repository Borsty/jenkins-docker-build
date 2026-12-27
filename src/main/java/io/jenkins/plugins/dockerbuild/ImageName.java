package io.jenkins.plugins.dockerbuild;

import com.google.cloud.tools.jib.api.ImageReference;
import com.google.cloud.tools.jib.api.InvalidImageReferenceException;
import hudson.AbortException;
import java.io.Serializable;

/**
 * Where an image is.
 *
 * @param qualifier tag or digest
 */
record ImageName(String registry, String repository, String qualifier) implements Serializable {
    static ImageName parse(String name) throws AbortException {
        try {
            ImageReference reference = ImageReference.parse(name);
            return new ImageName(reference.getRegistry(), reference.getRepository(), reference.getQualifier());
        } catch (InvalidImageReferenceException e) {
            throw new AbortException("Not a valid image name: " + name);
        }
    }

    static void requireTag(String tag) throws AbortException {
        if (!ImageReference.isValidTag(tag)) {
            throw new AbortException("Not a valid tag: " + tag);
        }
    }

    @Override
    public String toString() {
        return registry + "/" + repository + (qualifier.startsWith("sha256:") ? "@" : ":") + qualifier;
    }
}
