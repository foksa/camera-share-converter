# Synthetic test fixtures

Run `generate_fixtures.sh` on a desktop FFmpeg build that includes libx264 and libx265. Outputs are placed in the gitignored `generated/` directory. These files contain only generated test patterns and tones.

Real A6700 clips must stay under the gitignored `private/` directory. Do not commit personal recordings.

After converting a source on Android, run `validate_output.sh SOURCE OUTPUT` to check the share-preset invariants and duration tolerance.
