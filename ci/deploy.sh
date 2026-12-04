#!/usr/bin/env bash
set -euo pipefail

if [ "${GITHUB_REF:-}" == 'refs/heads/master' ] && [ "${GITHUB_EVENT_NAME:-}" == 'push' ]; then
    mkdir -p ci/deploy
    # delete decrypted keys on exit, even if a step fails
    trap 'rm -rf ci/deploy' EXIT

    openssl aes-256-cbc -pass env:GPG_ENCPHRASE -in ci/pubkeys.asc.enc -out ci/deploy/pubkeys.asc -pbkdf2 -d
    openssl aes-256-cbc -pass env:GPG_ENCPHRASE -in ci/prikeys.asc.enc -out ci/deploy/prikeys.asc -pbkdf2 -d
    gpg --batch --fast-import ci/deploy/pubkeys.asc
    gpg --batch --fast-import ci/deploy/prikeys.asc

    mvn -B deploy -P ossrh --settings ci/mvnsettings.xml
fi
