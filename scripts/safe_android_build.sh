#!/bin/bash
set -euo pipefail
readonly SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
if [[ "${1:-}" == "test" ]]; then
  shift
  exec /usr/bin/python3 "$SCRIPT_DIR/safe_ios_validation.py" android-test "$@"
fi
if [[ "$#" == 1 && ( "$1" == "--help" || "$1" == "-h" ) ]]; then
  exec /usr/bin/python3 "$SCRIPT_DIR/safe_ios_validation.py" --help
fi
exec /usr/bin/python3 "$SCRIPT_DIR/safe_ios_validation.py" android "$@"
