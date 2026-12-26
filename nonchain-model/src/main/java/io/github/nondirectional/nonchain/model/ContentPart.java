package io.github.nondirectional.nonchain.model;

/** A model-visible part of a message. */
public sealed interface ContentPart permits TextPart, ImagePart, ImageUrlPart {
}
