.PHONY: check check-rapp check-android

check: check-rapp check-android

check-rapp:
	cd apps/StarDoor && npm test
	cd apps/StarDoor && npm run check && npm run lint && node_modules/.bin/tsc --noEmit
	cd apps/StarDoor && npm run build && node_modules/.bin/rapp verify build/StarDoor.rpk

check-android:
	cd apps/android && python3 -IB -m unittest discover -s tools -p 'test_*.py'
	cd apps/android && bash tools/verify-doorlite.sh
