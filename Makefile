# Run from the repository root. Native Go and Gradle commands remain supported.
.DEFAULT_GOAL := help
.PHONY: help check check-server check-android build build-server build-android test-server-bin

help:
	@echo "make check          Go checks and Android tests (including the Go integration test)"
	@echo "make check-server   Go formatting, vet and race-enabled tests"
	@echo "make check-android  Android unit/integration tests and lint"
	@echo "make build          All four server binaries and the release APK in dist/"
	@echo "make build-server   Linux and Windows binaries for amd64 and arm64"
	@echo "make build-android  Release APK"

check: check-server check-android

check-server:
	@files="$$(gofmt -l server)"; if [ -n "$$files" ]; then echo "Run gofmt on:"; echo "$$files"; exit 1; fi
	go -C server vet ./...
	go -C server test -race ./...

# A host executable is required even if cross-compiling the release binaries.
test-server-bin:
	go -C server build -o ../dist/test/pbserver .

check-android: test-server-bin
	cd android && PENBRIDGE_SERVER_BIN="$(CURDIR)/dist/test/pbserver" ./gradlew testDebugUnitTest lintDebug

build: build-server build-android

build-server:
	@set -eu; for os in windows linux; do \
		ext=""; if [ "$$os" = windows ]; then ext=".exe"; fi; \
		for arch in amd64 arm64; do \
			echo "Building $$os/$$arch"; \
			CGO_ENABLED=0 GOOS=$$os GOARCH=$$arch go -C server build -trimpath \
				-ldflags="-s -w" -o "../dist/PenBridge-Server-$$os-$$arch$$ext" .; \
		done; \
	done

build-android:
	cd android && ./gradlew assembleRelease
	mkdir -p dist
	cp android/app/build/outputs/apk/release/app-release.apk dist/PenBridge.apk
