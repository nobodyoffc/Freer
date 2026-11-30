package com.fc.fc_ajdk.data.feipData;

/**
 * A published work of FEIP21 Text, FEIP24 Image or FEIP25 Video: the rows of the {@code text},
 * {@code image} and {@code video} indices. The three share every field of {@link Image}; Text
 * adds {@code type} (essay, note, article…), and Text and Video may name a {@code cover}, the
 * id of a FEIP24 Image. The chain holds the record; the bytes live on DISK under {@code did}.
 */
public class Work extends Image {
	private String type;
	private String cover;

	public String getType() {
		return type;
	}

	public void setType(String type) {
		this.type = type;
	}

	public String getCover() {
		return cover;
	}

	public void setCover(String cover) {
		this.cover = cover;
	}
}
