#!/bin/sh
# Compile and start the Music Playlist app
mkdir -p out
javac -d out src/*.java && java -cp out Main
