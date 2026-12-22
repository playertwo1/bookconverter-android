package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import java.io.File

internal interface DriveUploadGateway {
    val isConnected: Boolean
    val selectedFolderName: String
    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile
    suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile
}

internal class DriveNotConnectedException :
    Exception("Conecte o Google Drive em Ajustes primeiro.")

internal fun GoogleDriveSettings.asUploadGateway(): DriveUploadGateway = object : DriveUploadGateway {
    override val isConnected: Boolean get() = this@asUploadGateway.isConnected
    override val selectedFolderName: String get() = this@asUploadGateway.selectedFolderName
    override suspend fun uploadToConfiguredFolder(
        fileName: String,
        mimeType: String,
        file: File,
    ): DriveUploadedFile = this@asUploadGateway.uploadToConfiguredFolder(
        fileName = fileName,
        mimeType = mimeType,
        file = file,
    )

    override suspend fun uploadToConfiguredFolder(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): DriveUploadedFile = this@asUploadGateway.uploadToConfiguredFolder(
        fileName = fileName,
        mimeType = mimeType,
        bytes = bytes,
    )
}
