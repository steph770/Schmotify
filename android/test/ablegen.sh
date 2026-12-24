#!/bin/bash
# Legt Dateien als einzigen Commit in einen Zweig: ablegen.sh <Zweig> <Dateien...>
set -e
zweig=$1; shift
t=$(mktemp -d); cp -r "$@" "$t"; cd "$t"
git init -q -b "$zweig" && git add -A
git -c user.name="github-actions" -c user.email="41898282+github-actions[bot]@users.noreply.github.com" commit -q -m "Lauf $GITHUB_RUN_NUMBER ($GITHUB_SHA)"
git push -q -f "https://x-access-token:$GH_TOKEN@github.com/$GITHUB_REPOSITORY.git" "$zweig"
