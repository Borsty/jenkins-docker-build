# Docker Build Plugin for Jenkins

Builds images and pushes them to a registry. For the Dockerfiles of most Java services, which only copy a jar into a
base image, it needs no Docker daemon:

```dockerfile
FROM 123456789012.dkr.ecr.eu-central-1.amazonaws.com/platform/java:2026-52
COPY /target/app.jar .
```

```groovy
def image = dockerBuild 'shop/checkout'
```

- **No Docker needed:** neither a daemon, nor its socket, nor root. Works when Jenkins itself runs in a container.
- **Fast:** usually only the layer with your files is uploaded. Layers of the base image are only transferred if the
  repository does not have them yet.
- **Your Dockerfile stays as it is.** If it has instructions that need Docker, such as `RUN` or several stages, the step
  uses the Docker of the node. Without one, it fails with a clear message.
- **Login to Amazon ECR** included, other registries work with user and password
- **Exactly this image:** the step returns the digest, so that a deployment cannot get another image with the same tag
- **Survives a restart** of Jenkins: the step builds the same image again and uploads only what is missing

![Page of an image](docs/image.png)

## Usage

```groovy
pipeline {
  agent any
  stages {
    stage('Image') {
      steps {
        script {
          def image = dockerBuild image: 'shop/checkout', tags: [env.BUILD_NUMBER, 'latest']
          env.IMAGE = image.ref // 123456789012.dkr.ecr.eu-central-1.amazonaws.com/shop/checkout@sha256:…
        }
      }
    }
  }
}
```

| Parameter | |
|---|---|
| `image` | Name of the image without registry and tag. In Amazon ECR, the repository has to exist. |
| `tags` | List of tags. Default: the number of the build |
| `context` | Directory that `COPY` starts from. Default: the current directory |
| `dockerfile` | Path in the context. Default: `Dockerfile` |
| `buildArgs` | Map of values for `ARG` |
| `registry` | Name or host of a registry. Default: the first one in the global configuration |
| `credentialsId` | Instead of the credentials in the global configuration |
| `baseCredentialsId` | Only if the base image is in a registry that needs a login and is not in the global configuration |

### Return value

```groovy
def image = dockerBuild image: 'shop/checkout', tags: [env.BUILD_NUMBER, 'latest']
echo image.names.latest               // 123456789012.dkr.ecr.eu-central-1.amazonaws.com/shop/checkout:latest
echo image.names[env.BUILD_NUMBER]    // 123456789012.dkr.ecr.eu-central-1.amazonaws.com/shop/checkout:42
```

`dockerBuild` returns a map:

| Key | Type | | Example |
|---|---|---|---|
| `names` | Map | Full name for every tag of the step | `[42: '…/shop/checkout:42', latest: '…/shop/checkout:latest']` |
| `name` | String | Full name with the first tag | `…/shop/checkout:42` |
| `ref` | String | Full name with the digest | `…/shop/checkout@sha256:9f2c…` |
| `repository` | String | Registry and image, without tag | `…/shop/checkout` |
| `tags` | List | Only the tags, in the order of the step | `['42', 'latest']` |
| `digest` | String | Digest of the image | `sha256:9f2c…` |
| `base` | String | Base image as in `FROM`, with registry | `…/platform/java:2026-52` |
| `baseDigest` | String | Digest of the base image that was used | `sha256:1b7e…` |

Tags with a dot or dash need quotes: `image.names['1.8.0']`. A tag that the step did not push gives `null`.

For deployments, use `ref` or the name with the build number. With `latest`, the name is the same as last time, so
some tools, such as Nomad, see no change and keep the old containers.

`registryLogin` returns the value of its block.

## Registries

In *Manage Jenkins » System » Docker images*, or with Configuration as Code:

```yaml
unclassified:
  dockerBuild:
    registries:
      - name: "test"
        host: "123456789012.dkr.ecr.eu-central-1.amazonaws.com"
        credentialsId: "ecr-push" # optional
      - name: "production"
        host: "210987654321.dkr.ecr.eu-central-1.amazonaws.com"
        credentialsId: "ecr-push-production"
      - host: "docker.io" # only for base images
        credentialsId: "docker-hub"
```

Steps push to the first registry, or to the one they name:

```groovy
dockerBuild image: 'shop/checkout', registry: 'production'
registryLogin(registry: 'production') { … }
```

If the base image is in another registry of the list, its login is used for that. A step can also use a registry that is
not in the list, with its host and `credentialsId`.

For Amazon ECR, the first of these is used:

1. the credentials, of the type *AWS Credentials* (or user and password, if you have a token already)
2. `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` and optionally `AWS_SESSION_TOKEN` in the environment of the build
3. only for builds on the built-in node: what else the AWS SDK finds, such as a web identity or a role

The key needs these permissions: `ecr:GetAuthorizationToken` on `*`; `ecr:BatchCheckLayerAvailability`,
`ecr:BatchGetImage` and `ecr:GetDownloadUrlForLayer` on all repositories; `ecr:InitiateLayerUpload`,
`ecr:UploadLayerPart`, `ecr:CompleteLayerUpload` and `ecr:PutImage` on those of the services.

## Other tools: scan, sign, copy

Scanners and similar tools have to pull the image, too. Inside of `registryLogin`, they find the login in the
environment and need no Docker either:

| Variable | |
|---|---|
| `REGISTRY_HOST` | Host of the registry |
| `REGISTRY_USERNAME`, `REGISTRY_PASSWORD` | The login. For Amazon ECR, it is valid for 12 hours. The password is hidden in the log. |
| `SNYK_REGISTRY_USERNAME`, `SNYK_REGISTRY_PASSWORD` | The same for the Snyk CLI, which only looks there |

`registryLogin` takes `registry` and `credentialsId`, like `dockerBuild`. Some examples:

```groovy
def image = dockerBuild 'shop/checkout'

// Trivy
registryLogin {
  withEnv(["IMAGE=${image.ref}"]) {
    sh 'TRIVY_USERNAME="$REGISTRY_USERNAME" TRIVY_PASSWORD="$REGISTRY_PASSWORD" trivy image --exit-code 1 "$IMAGE"'
  }
}

// Snyk, with the plugin https://plugins.jenkins.io/snyk-security-scanner/
registryLogin {
  snykSecurity snykInstallation: 'snyk', snykTokenId: 'snyk', additionalArguments: "--docker ${image.name}"
}

// Any tool with a login command of its own
registryLogin {
  sh 'echo "$REGISTRY_PASSWORD" | crane auth login "$REGISTRY_HOST" --username "$REGISTRY_USERNAME" --password-stdin'
}
```

Write the variables in single quotes, so that the shell fills them in and not Groovy.

If a scan fails, the pipeline stops before the deployment. The image is in the registry by then.

## Supported instructions

`FROM`, `ARG`, `COPY`, `ENV`, `LABEL`, `WORKDIR`, `USER`, `EXPOSE`, `VOLUME`, `STOPSIGNAL`, `ENTRYPOINT` and `CMD`, also
with variables, wildcards and `.dockerignore`. The rest of the configuration, such as a `HEALTHCHECK`, comes from the
base image.

These need Docker: `RUN`, `ADD`, `HEALTHCHECK`, `ONBUILD`, `SHELL`, several stages, `FROM scratch`, and `COPY` with `--from`
or with names instead of numbers in `--chown`.

### With the Docker of the node

If the Dockerfile has one of them, the step runs `docker build` (with Buildx) and `docker push` on the node. The log says
why. Parameters, login, return value and the page of the build are the same, with these differences:

- The image is for the platform of the node.
- Built again, for example after a restart of Jenkins, it can get another digest.
- The node does not stay logged in, the login is in a temporary configuration.
- `buildArgs` are visible in the history of the image, as always with Docker. Do not use them for passwords.

## Works well with

Optional, this plugin needs none of them:

- [Docker Service](https://github.com/Borsty/jenkins-docker-service) starts the image for tests, and pulls it with the login of `registryLogin`
- [Nomad Deploy](https://github.com/Borsty/jenkins-nomad-deploy) deploys exactly this image: `vars: [image: image.ref]`

## Good to know

- If the base image is for several platforms, the one for `linux/amd64` is used.
- A new directory in `WORKDIR` is created when the container starts and belongs to root. With Docker, it belongs to the
  `USER`.
- Directories that exist in the base image keep their owner and permissions. To know them, the step reads the layers of
  the base image from the top until it finds the directory, and remembers the result in `caches/docker-build` on the agent.
- HTTP without encryption is only allowed for registries on `localhost`.
- Tested against the Docker registry with the login of Amazon ECR, compared with the result of `docker build`. Not tested
  yet: the real Amazon ECR, Windows agents.

## Development

`mvn verify` builds and tests the plugin, `mvn hpi:run` starts a Jenkins with it. Needs JDK 21 and Maven 3.9.6 or newer.

The registry client is that of [Jib](https://github.com/GoogleContainerTools/jib). This plugin is not made or endorsed by
Docker, Google or Amazon.

## License

[MIT](LICENSE)
