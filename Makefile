.PHONY: tables test python-test java-test package

tables:
	python3 scripts/reproduce.py

test: python-test java-test

python-test:
	PYTHONPATH=python/src:scripts python3 -m unittest discover -s python/tests

java-test:
	mvn --batch-mode --no-transfer-progress -f java/pom.xml test

package:
	mvn --batch-mode --no-transfer-progress -f java/pom.xml clean package
