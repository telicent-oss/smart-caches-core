#!/usr/bin/env bash
#
# Copyright (C) Telicent Ltd
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

set -euo pipefail

dls_module_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
dls_repo_dir="$(dirname -- "$dls_module_dir")"
dls_output_dir="${1:-$PWD/lifecycle-growth-results}"
# Package both modules so the benchmark uses the current lifecycle implementation and test fixture.
mvn -f "$dls_repo_dir/pom.xml" -pl distribution-lifecycle,benchmarks package -DskipTests
dls_classpath="$dls_module_dir/target/benchmarks.jar"
mkdir -p -- "$dls_output_dir"
java -version > "$dls_output_dir/java-version.txt" 2>&1

for dls_fork in 1 2; do
    for dls_backend in h2 file; do
        printf 'Running %s, fork %s\n' "$dls_backend" "$dls_fork"
        java -Xms512m -Xmx512m -Dslf4j.provider=org.slf4j.nop.NOPServiceProvider -cp "$dls_classpath" \
            io.telicent.smart.caches.benchmarks.AppLifecycleStoreFileBenchmark \
            "$dls_backend" 100 1000 4000 10000 20000 \
            > "$dls_output_dir/$dls_backend-$dls_fork.csv" 2> "$dls_output_dir/$dls_backend-$dls_fork.log"
    done
done
