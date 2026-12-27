# Changelog

## v0.3

- **New:** Dockerfiles with `RUN`, several stages and so on are built with the Docker of the node, if it has one
- Simple Dockerfiles still need no Docker

## v0.2

- **Breaking:** `snykRegistryLogin` is now `registryLogin` and works with any tool
- **Fixed:** the icon was sometimes replaced by another one

## v0.1

- First release: `dockerBuild` builds and pushes images from simple Dockerfiles without Docker
- Works with ECR and several registries
