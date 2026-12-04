# מצב נהיגה (Car launcher)
Android car-mode launcher: navigation, Spotify controls, favorite contacts, WhatsApp/SMS messages with read-aloud and voice reply, today's agenda. Opens automatically when the phone connects to the car's Bluetooth.

Trip log & car management (v1.21): records every drive by GPS between Bluetooth connect/disconnect, marks work trips by saved workplaces, monthly km report to share, odometer, test/insurance/service reminders, and a fuel log with km/l.

APK: https://github.com/ilanshahaf-droid/car-launcher/releases/download/latest/app-debug.apk

Backup (v1.23): Google sign-in through Supabase (same project as סדר יום) syncs the car data to table `car_log` — run `supabase/car.sql` once and add `com.ilan.carlauncher://auth` to Auth › URL Configuration › Redirect URLs. Also save/restore a backup file.
