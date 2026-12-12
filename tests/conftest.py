import os
import sys

# Make src/ importable as plain modules (e.g. `import triage_orchestrator`).
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "src"))
