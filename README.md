# LightServer

A minimal Minecraft server built with Minestom and Gradle. Players join in Adventure
mode on a 32x32 stone platform.

## Requirements

- Java 25

## Run

```sh
./gradlew run
```

Connect from Minecraft at `127.0.0.1:25565`. The server binds to loopback and uses
offline authentication, so it is intended for local development and is not exposed
to other machines.

The platform covers block coordinates `x=0..31`, `z=0..31` at `y=0`. Players spawn
in the center at `x=16.5`, `y=1`, `z=16.5`.
