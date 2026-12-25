
## CellTracker

**CellTracker** is an open-source location-finding app that uses a variety of geolocation sources. The project was originally created as a free and open-source alternative to NetMonitor, available to everyone.

## Location Sources

CellTracker currently supports three location sources:

   - **GPS** — determines coordinates using satellite navigation.
   - **Cell** — estimates location from cellular tower data using a database.
   - **Bluetooth (BLE)** — detects and analyzes nearby Bluetooth devices.

## What Is CellTracker For?

CellTracker’s main goal is to help you quickly find places you already know using the available location sources.

For example:

- Quickly identify which bus or train stop you’re at.
- Find a familiar place nearby.
- Estimate your location when GPS is unavailable.
- Use alternative positioning methods similar to those used by system location services (Google Services).

In addition to everyday use, CellTracker offers tools for experimentation:

- Explore nearby cellular towers and how many there are.
- Analyze cellular network characteristics and parameters.
- Experiment with BLE devices.
- Study the surrounding radio environment and how it changes.

## Important Warning

CellTracker collects and stores a significant amount of technical metadata. This includes information about cellular towers, their frequency characteristics, and the complete history of detected Bluetooth devices.

**By using the app, you are responsible for the data you collect, store, and use.**
The project author is not responsible for users’ actions or the consequences of using the app.

## Data Storage and Privacy

A few important points to keep in mind:

- All CellTracker data is written to local storage and kept directly on your device.
- While recording, the app may save information about everything detected by your device’s hardware.
- Saved data may contain a detailed history of detected cellular towers and Bluetooth devices.

If you’re concerned about how much information is collected, you can turn off recording for specific data categories, such as BLE or Cell, in the app’s settings. Use the app responsibly and be mindful of the data it collects.

## What’s Next?

Development of CellTracker doesn’t stop with its current features. The author plans to expand the project gradually.

Planned features include:

1. **Wi-Fi as an additional location source**

   Determine location based on nearby Wi-Fi networks.

2. **Browse and search for places on a map**
   A simple tool for finding places of interest and exploring the surrounding area. It won’t offer full navigation—think of it as a convenient map and street viewer.

3. **An expanded marker system**
    More options for creating, managing, and organizing your own markers.

4. **Themes**
    Options for customizing the app’s appearance.

## Project Background

CellTracker was inspired by existing apps such as NetMonitor and Organic Maps. Some ideas and concepts were adapted from those projects to suit CellTracker’s goals. Information about the components and libraries used, along with their licenses, can be found under Settings → About.

---

CellTracker is more than just a way to determine coordinates. It’s a tool for exploring your surroundings, experimenting with wireless networks, and quickly finding familiar places.

