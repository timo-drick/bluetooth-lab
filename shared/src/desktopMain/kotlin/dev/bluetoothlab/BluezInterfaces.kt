@file:Suppress("FunctionName")
package dev.bluetoothlab

import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.Variant

@DBusInterfaceName("org.bluez.Adapter1")
interface BluezAdapter : DBusInterface {
    fun SetDiscoveryFilter(filter: Map<String, Variant<*>>)
    fun StartDiscovery()
    fun StopDiscovery()
}
@DBusInterfaceName("org.bluez.Device1")
interface BluezDevice : DBusInterface {
    fun Connect()
    fun Disconnect()
}
@DBusInterfaceName("org.bluez.GattCharacteristic1")
interface BluezCharacteristic : DBusInterface {
    fun ReadValue(options: Map<String, Variant<*>>): ByteArray
    fun WriteValue(value: ByteArray, options: Map<String, Variant<*>>)
    fun StartNotify()
    fun StopNotify()
}
