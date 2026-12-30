# Compatibility entry point for existing scripts.
import sys

sys.dont_write_bytecode = True
from zipentrydelta import cli, demo, main, make_patch, read_bundle, recommended, report, restore

if __name__ == '__main__':
    cli()
