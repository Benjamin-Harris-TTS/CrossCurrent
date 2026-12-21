# master

The coordinator. It tracks which worker owns which region, watches load on
each worker, and moves regions between workers as players spread out or
crowd together.
