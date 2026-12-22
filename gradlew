#!/bin/sh
exec ./gradlew-real :app:assembleArmeabiGenericNormalDebug --no-daemon -x lint --stacktrace
