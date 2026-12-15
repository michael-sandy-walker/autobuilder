"""Where Autobuilder's own sources are, since T4-MN split them into Maven modules (autobuilder-*/src/...).

Scripts import this instead of naming src/main/java: a class is found in whichever module holds it.

    from source_roots import ROOT, main_roots, test_roots, application_yml, java_file
"""
import glob, os

ROOT = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
PACKAGE = 'com/walpro/autobuilder'


def modules():
    return sorted(d for d in glob.glob(os.path.join(ROOT, 'autobuilder-*')) if os.path.isfile(os.path.join(d, 'pom.xml')))


def main_roots():
    """Every module's src/main/java."""
    return [os.path.join(m, 'src/main/java') for m in modules() if os.path.isdir(os.path.join(m, 'src/main/java'))]


def test_roots():
    """Every module's src/test/java."""
    return [os.path.join(m, 'src/test/java') for m in modules() if os.path.isdir(os.path.join(m, 'src/test/java'))]


def resources():
    return os.path.join(ROOT, 'autobuilder-application/src/main/resources')


def application_yml():
    return os.path.join(resources(), 'application.yml')


def java_file(path):
    """The file for a source path given as 'com/walpro/...java' or 'src/main/java/com/walpro/...java' (the layout
    before the split); None when no module holds it."""
    rel = path.split('src/main/java/', 1)[-1]
    for root in main_roots():
        full = os.path.join(root, rel)
        if os.path.isfile(full):
            return full
    return None


def walk_main():
    """(root, dirpath, filenames) over every module's main sources."""
    for root in main_roots():
        for d, _, files in os.walk(root):
            yield root, d, files
